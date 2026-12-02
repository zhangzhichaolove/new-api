package model

import (
	"errors"
	"os"
	"path/filepath"
	"testing"

	"github.com/QuantumNous/new-api/common"
	"github.com/glebarez/sqlite"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/driver/mysql"
	"gorm.io/driver/postgres"
	"gorm.io/gorm"
	"gorm.io/gorm/schema"
)

func TestRefundSubscriptionPreConsumeUsesSingleTransaction(t *testing.T) {
	for _, dialect := range []common.DatabaseType{common.DatabaseTypeSQLite, common.DatabaseTypeMySQL, common.DatabaseTypePostgreSQL} {
		t.Run(string(dialect), func(t *testing.T) {
			var driver gorm.Dialector
			switch dialect {
			case common.DatabaseTypeSQLite:
				dbPath := filepath.Join(t.TempDir(), "subscription-refund.db")
				driver = sqlite.Open(dbPath + "?_pragma=busy_timeout(100)")
			case common.DatabaseTypeMySQL:
				dsn := os.Getenv("TEST_MYSQL_DSN")
				if dsn == "" {
					t.Skip("TEST_MYSQL_DSN is not configured")
				}
				driver = mysql.Open(dsn)
			case common.DatabaseTypePostgreSQL:
				dsn := os.Getenv("TEST_POSTGRES_DSN")
				if dsn == "" {
					t.Skip("TEST_POSTGRES_DSN is not configured")
				}
				driver = postgres.Open(dsn)
			}
			db, err := gorm.Open(driver, &gorm.Config{NamingStrategy: schema.NamingStrategy{TablePrefix: "subscription_refund_test_"}})
			require.NoError(t, err)
			sqlDB, err := db.DB()
			require.NoError(t, err)
			sqlDB.SetMaxOpenConns(2)
			oldDB, oldLogDB := DB, LOG_DB
			oldMainType, oldLogType := common.MainDatabaseType(), common.LogDatabaseType()
			DB, LOG_DB = db, db
			common.SetDatabaseTypes(dialect, dialect)
			t.Cleanup(func() {
				DB, LOG_DB = oldDB, oldLogDB
				common.SetDatabaseTypes(oldMainType, oldLogType)
				assert.NoError(t, db.Migrator().DropTable(&SubscriptionPreConsumeRecord{}, &UserSubscription{}))
				assert.NoError(t, sqlDB.Close())
			})
			require.NoError(t, db.AutoMigrate(&UserSubscription{}, &SubscriptionPreConsumeRecord{}))
			var version string
			versionQuery := "SELECT version()"
			if dialect == common.DatabaseTypeSQLite {
				versionQuery = "SELECT sqlite_version()"
			}
			require.NoError(t, db.Raw(versionQuery).Scan(&version).Error)
			t.Logf("database version: %s", version)

			subscription := &UserSubscription{
				Id:          1,
				UserId:      1,
				AmountTotal: 1000,
				AmountUsed:  400,
				Status:      "active",
			}
			require.NoError(t, db.Create(subscription).Error)
			record := &SubscriptionPreConsumeRecord{
				RequestId:          "subscription-refund-single-transaction",
				UserId:             subscription.UserId,
				UserSubscriptionId: subscription.Id,
				PreConsumed:        150,
				Status:             "consumed",
			}
			require.NoError(t, db.Create(record).Error)

			// If the idempotency record cannot be saved, the quota refund must roll back too.
			saveError := errors.New("refund record write failed")
			require.NoError(t, db.Callback().Update().Before("gorm:update").Register("refund_record_failure", func(tx *gorm.DB) {
				if _, ok := tx.Statement.Dest.(*SubscriptionPreConsumeRecord); ok {
					tx.AddError(saveError)
				}
			}))
			require.ErrorIs(t, RefundSubscriptionPreConsume(record.RequestId), saveError)
			var unchangedSubscription UserSubscription
			require.NoError(t, db.First(&unchangedSubscription, subscription.Id).Error)
			assert.EqualValues(t, 400, unchangedSubscription.AmountUsed)
			var unchangedRecord SubscriptionPreConsumeRecord
			require.NoError(t, db.First(&unchangedRecord, record.Id).Error)
			assert.Equal(t, "consumed", unchangedRecord.Status)
			require.NoError(t, db.Callback().Update().Remove("refund_record_failure"))

			require.NoError(t, RefundSubscriptionPreConsume(record.RequestId))

			var refundedSubscription UserSubscription
			require.NoError(t, db.First(&refundedSubscription, subscription.Id).Error)
			assert.EqualValues(t, 250, refundedSubscription.AmountUsed)

			var refundedRecord SubscriptionPreConsumeRecord
			require.NoError(t, db.First(&refundedRecord, record.Id).Error)
			assert.Equal(t, "refunded", refundedRecord.Status)

			// Retrying the same request must not refund the subscription twice.
			require.NoError(t, RefundSubscriptionPreConsume(record.RequestId))
			require.NoError(t, db.First(&refundedSubscription, subscription.Id).Error)
			assert.EqualValues(t, 250, refundedSubscription.AmountUsed)

			// A failed SQLite COMMIT used to leave a pooled connection inside a
			// transaction. Verify the pool remains usable for later transactions.
			require.NoError(t, db.Transaction(func(tx *gorm.DB) error {
				return tx.Model(&UserSubscription{}).
					Where("id = ?", subscription.Id).
					Update("amount_used", gorm.Expr("amount_used + ?", 1)).Error
			}))
			require.NoError(t, db.First(&refundedSubscription, subscription.Id).Error)
			assert.EqualValues(t, 251, refundedSubscription.AmountUsed)

			// Reservations remain strict, while completed requests can exhaust the plan.
			require.Error(t, PostConsumeUserSubscriptionDelta(subscription.Id, 900))
			require.NoError(t, db.First(&refundedSubscription, subscription.Id).Error)
			assert.EqualValues(t, 251, refundedSubscription.AmountUsed)
			applied, err := SettleUserSubscriptionDelta(subscription.Id, 900)
			require.NoError(t, err)
			assert.EqualValues(t, 749, applied)
			require.NoError(t, db.First(&refundedSubscription, subscription.Id).Error)
			assert.EqualValues(t, 1000, refundedSubscription.AmountUsed)

			// An old refund retry must not undo a later request's settlement.
			require.NoError(t, RefundSubscriptionPreConsume(record.RequestId))
			require.NoError(t, db.First(&refundedSubscription, subscription.Id).Error)
			assert.EqualValues(t, 1000, refundedSubscription.AmountUsed)
		})
	}
}
