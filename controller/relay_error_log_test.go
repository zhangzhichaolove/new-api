package controller

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/QuantumNous/new-api/common"
	"github.com/QuantumNous/new-api/constant"
	"github.com/QuantumNous/new-api/model"
	relaycommon "github.com/QuantumNous/new-api/relay/common"
	"github.com/QuantumNous/new-api/relay/helper"
	"github.com/QuantumNous/new-api/relaykit/types"
	"github.com/QuantumNous/new-api/service"

	"github.com/gin-gonic/gin"
	"github.com/glebarez/sqlite"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func TestProcessChannelErrorUsesSnapshotWithoutLeakingChannelMetadata(t *testing.T) {
	gin.SetMode(gin.TestMode)
	previousDB, previousLogDB := model.DB, model.LOG_DB
	previousRedisEnabled := common.RedisEnabled
	previousMainDatabaseType := common.MainDatabaseType()
	previousLogDatabaseType := common.LogDatabaseType()
	previousErrorLogEnabled := constant.ErrorLogEnabled

	database, err := gorm.Open(sqlite.Open(":memory:"), &gorm.Config{})
	require.NoError(t, err)
	sqlDB, err := database.DB()
	require.NoError(t, err)
	sqlDB.SetMaxOpenConns(1)
	require.NoError(t, database.AutoMigrate(&model.User{}, &model.Log{}))
	model.DB, model.LOG_DB = database, database
	common.RedisEnabled = false
	common.SetDatabaseTypes(common.DatabaseTypeSQLite, common.DatabaseTypeSQLite)
	constant.ErrorLogEnabled = true
	t.Cleanup(func() {
		model.DB, model.LOG_DB = previousDB, previousLogDB
		common.RedisEnabled = previousRedisEnabled
		common.SetDatabaseTypes(previousMainDatabaseType, previousLogDatabaseType)
		constant.ErrorLogEnabled = previousErrorLogEnabled
		require.NoError(t, sqlDB.Close())
	})

	require.NoError(t, database.Create(&model.User{Id: 7, Username: "log-owner", Group: "default"}).Error)
	recorder := httptest.NewRecorder()
	ctx, _ := gin.CreateTestContext(recorder)
	ctx.Request = httptest.NewRequest(http.MethodPost, "/v1/chat/completions", nil)
	ctx.Set("id", 7)
	ctx.Set("username", "log-owner")
	ctx.Set("token_name", "test-token")
	ctx.Set("token_id", 11)
	ctx.Set("original_model", "gpt-6-sol")
	ctx.Set("group", "default")
	ctx.Set("channel_id", 202)
	ctx.Set("channel_name", "mutable-context-channel")
	ctx.Set("channel_type", 9)
	ctx.Set("use_channel", []string{"101"})
	common.SetContextKey(ctx, constant.ContextKeyRequestStartTime, time.Now().Add(-time.Second))

	channelSnapshot := types.ChannelError{
		ChannelId:   101,
		ChannelType: 1,
		ChannelName: "snapshot-channel",
		AutoBan:     false,
	}
	apiErr := types.NewOpenAIError(errors.New("auth_unavailable: no auth available (providers=codex, model=gpt-6-luna)"), types.ErrorCodeBadResponseStatusCode, http.StatusBadGateway)
	info := &relaycommon.RelayInfo{
		OriginModelName: "gpt-6-sol",
		ChannelMeta: &relaycommon.ChannelMeta{
			IsModelMapped:     true,
			UpstreamModelName: "gpt-6-luna",
		},
	}

	processChannelError(ctx, channelSnapshot, apiErr, info)

	var stored model.Log
	require.NoError(t, database.First(&stored).Error)
	assert.Equal(t, channelSnapshot.ChannelId, stored.ChannelId)
	storedOther, err := common.StrToMap(stored.Other)
	require.NoError(t, err)
	assert.Equal(t, float64(http.StatusBadGateway), storedOther["status_code"])
	for _, key := range []string{"channel_id", "channel_name", "channel_type"} {
		assert.NotContains(t, storedOther, key)
	}
	adminInfo, ok := storedOther["admin_info"].(map[string]any)
	require.True(t, ok)
	assert.Equal(t, []any{"101"}, adminInfo["use_channel"])

	logs, total, err := model.GetUserLogs(7, model.LogFilter{Type: model.LogTypeError}, 0, 10)
	require.NoError(t, err)
	require.Equal(t, int64(1), total)
	require.Len(t, logs, 1)
	assert.Contains(t, logs[0].Content, "model=gpt-6-sol")
	assert.NotContains(t, logs[0].Content, "gpt-6-luna")
	assert.Equal(t, channelSnapshot.ChannelId, logs[0].ChannelId)
	assert.Empty(t, logs[0].ChannelName)
	userOther, err := common.StrToMap(logs[0].Other)
	require.NoError(t, err)
	assert.NotContains(t, userOther, "admin_info")
	for _, key := range []string{"channel_id", "channel_name", "channel_type"} {
		assert.NotContains(t, userOther, key)
	}
}

func TestMappedRelayErrorLogVisibilityDatabaseMatrix(t *testing.T) {
	gin.SetMode(gin.TestMode)
	previousErrorLog, previousAdminOnly := constant.ErrorLogEnabled, constant.ErrorLogAdminOnlyEnabled
	constant.ErrorLogEnabled, constant.ErrorLogAdminOnlyEnabled = true, false
	t.Cleanup(func() {
		constant.ErrorLogEnabled, constant.ErrorLogAdminOnlyEnabled = previousErrorLog, previousAdminOnly
	})
	for _, database := range []struct {
		kind, env string
		typ       common.DatabaseType
	}{
		{"sqlite", "", common.DatabaseTypeSQLite},
		{"mysql", "AUDIT_MYSQL_DSN", common.DatabaseTypeMySQL},
		{"postgres", "AUDIT_POSTGRES_DSN", common.DatabaseTypePostgreSQL},
	} {
		t.Run(database.kind, func(t *testing.T) {
			dsn := os.Getenv(database.env)
			if database.env != "" && dsn == "" {
				t.Skip(database.env + " is not configured")
			}
			db, _ := newAuditTestDatabase(t, database.kind, dsn)
			useLogExportDatabases(t, db, db, database.typ, database.typ)
			require.NoError(t, db.AutoMigrate(&model.User{}, &model.Channel{}, &model.Log{}))
			require.NoError(t, db.Create(&model.User{Id: 7, Username: "mapped-error-owner", Role: common.RoleCommonUser}).Error)
			require.NoError(t, db.Create(&model.Channel{Id: 1, Name: "mapped-error-channel"}).Error)
			for i, test := range []struct {
				requested string
				mapped    bool
			}{
				{"gpt-6-sol", true},
				{"gpt-6-sol-plus", true},
				{"gpt-6-luna", false},
			} {
				t.Run(test.requested, func(t *testing.T) {
					requestID := fmt.Sprintf("mapped-error-%d", i)
					ctx, _ := gin.CreateTestContext(httptest.NewRecorder())
					ctx.Request = httptest.NewRequest(http.MethodPost, "/v1/responses", nil)
					ctx.Set("id", 7)
					ctx.Set("username", "mapped-error-owner")
					ctx.Set("token_id", i+1)
					ctx.Set("original_model", test.requested)
					ctx.Set(common.RequestIdKey, requestID)
					info := &relaycommon.RelayInfo{
						OriginModelName: test.requested,
						ChannelMeta: &relaycommon.ChannelMeta{
							ChannelId: 1, IsModelMapped: test.mapped, UpstreamModelName: "gpt-6-luna",
						},
					}
					message := "auth_unavailable: no auth available (providers=codex, model=gpt-6-luna)"
					apiErr := types.WithOpenAIError(types.OpenAIError{Message: message, Type: "upstream_error", Code: "auth_unavailable"}, http.StatusServiceUnavailable)
					service.RecordRelayErrorLog(ctx, 1, apiErr, info)
					filter := model.LogFilter{RequestId: requestID}
					original := "status_code=503, " + message
					want := fmt.Sprintf("status_code=503, auth_unavailable: no auth available (providers=codex, model=%s)", test.requested)

					var stored model.Log
					require.NoError(t, db.Where("request_id = ?", requestID).First(&stored).Error)
					assert.Equal(t, original, stored.Content, "stored diagnostics retain the real upstream model")
					assert.Equal(t, message, apiErr.Error(), "recording does not mutate the retry/diagnostic error")
					if test.mapped {
						var other map[string]any
						require.NoError(t, common.UnmarshalJsonStr(stored.Other, &other))
						assert.Equal(t, "gpt-6-luna", other["upstream_model_name"], "the log keeps its own mapping snapshot")
					}

					own, total, err := model.GetUserLogs(7, filter, 0, 10)
					require.NoError(t, err)
					require.EqualValues(t, 1, total)
					require.Len(t, own, 1)
					assert.Equal(t, want, own[0].Content)
					tokenLogs, err := model.GetLogByTokenId(i + 1)
					require.NoError(t, err)
					require.Len(t, tokenLogs, 1)
					assert.Equal(t, want, tokenLogs[0].Content)

					var ownExport []string
					require.NoError(t, model.StreamUserLogs(context.Background(), 7, filter, func(log *model.Log) error {
						ownExport = append(ownExport, log.Content)
						return nil
					}))
					assert.Equal(t, []string{want}, ownExport)
					for _, role := range []int{common.RoleAdminUser, common.RoleRootUser} {
						adminLogs, total, err := model.GetAllLogs(filter, 0, 10)
						require.NoError(t, err)
						require.EqualValues(t, 1, total)
						require.Len(t, adminLogs, 1)
						if role == common.RoleRootUser {
							model.FormatRootLogs(adminLogs)
						} else {
							model.FormatAdminLogs(adminLogs)
						}
						assert.Equal(t, original, adminLogs[0].Content)
						var adminExport []string
						require.NoError(t, model.StreamAllLogs(context.Background(), filter, role, func(log *model.Log) error {
							adminExport = append(adminExport, log.Content)
							return nil
						}))
						assert.Equal(t, []string{original}, adminExport)
					}
				})
			}
		})
	}
}

func TestClientRelayErrorPreservesOriginalDiagnostics(t *testing.T) {
	const message = "auth_unavailable: no auth available (providers=codex, model=gpt-6-luna)"
	const want = "auth_unavailable: no auth available (providers=codex, model=gpt-6-sol)"
	for _, test := range []struct {
		name string
		err  *types.NewAPIError
	}{
		{"OpenAI", types.WithOpenAIError(types.OpenAIError{Message: message, Type: "upstream_error", Code: "auth_unavailable"}, http.StatusServiceUnavailable, types.ErrOptionWithSkipRetry())},
		{"Claude", types.WithClaudeError(types.ClaudeError{Message: message, Type: "auth_unavailable"}, http.StatusServiceUnavailable)},
		{"native", types.NewErrorWithStatusCode(errors.New(message), types.ErrorCodeBadResponseStatusCode, http.StatusServiceUnavailable)},
	} {
		t.Run(test.name, func(t *testing.T) {
			info := &relaycommon.RelayInfo{OriginModelName: "gpt-6-sol", ChannelMeta: &relaycommon.ChannelMeta{UpstreamModelName: "gpt-6-luna", IsModelMapped: true}}
			before := *test.err
			projected := service.ClientRelayError(test.err, info)
			require.NotNil(t, projected)
			assert.Equal(t, want, projected.Error())
			assert.Equal(t, want, projected.ToOpenAIError().Message)
			assert.Equal(t, want, projected.ToClaudeError().Message)
			assert.Equal(t, http.StatusServiceUnavailable, projected.StatusCode)
			assert.Equal(t, test.err.GetErrorCode(), projected.GetErrorCode())
			assert.Equal(t, test.err.GetErrorType(), projected.GetErrorType())
			assert.Equal(t, types.IsSkipRetryError(test.err), types.IsSkipRetryError(projected))
			assert.Equal(t, before, *test.err, "client formatting leaves the original protocol error untouched")
			assert.Equal(t, message, test.err.ToOpenAIError().Message)
			assert.Equal(t, message, test.err.ToClaudeError().Message)
		})
	}
}

func TestClientRelayErrorReplacesOnlyCompleteUpstreamModelNames(t *testing.T) {
	for _, test := range []struct {
		name, requested, upstream, message, want string
	}{
		{"quoted occurrences", "gpt-6-sol", "gpt-6-luna", `Model "gpt-6-luna" rejected: model=gpt-6-luna`, `Model "gpt-6-sol" rejected: model=gpt-6-sol`},
		{"trailing sentence punctuation", "gpt-6-sol", "gpt-6-luna", "Model gpt-6-luna.", "Model gpt-6-sol."},
		{"version suffix", "gpt-6-sol", "gpt-6-luna", "Model gpt-6-luna.1 unavailable", "Model gpt-6-luna.1 unavailable"},
		{"other model prefixes and suffixes", "gpt-6-sol", "gpt-6-luna", "gpt-6-luna-preview xgpt-6-luna gpt-6-luna_x", "gpt-6-luna-preview xgpt-6-luna gpt-6-luna_x"},
		{"alias contains upstream name", "gpt-6-luna-public", "gpt-6-luna", "request=gpt-6-luna-public, model=gpt-6-luna", "request=gpt-6-luna-public, model=gpt-6-luna-public"},
		{"slash alias preserves existing occurrences", "vendor/gpt-6-luna", "gpt-6-luna", "model=gpt-6-luna, request=vendor/gpt-6-luna, retry=gpt-6-luna", "model=vendor/gpt-6-luna, request=vendor/gpt-6-luna, retry=vendor/gpt-6-luna"},
		{"colon alias preserves existing occurrences", "vendor:gpt-6-luna", "gpt-6-luna", "model=gpt-6-luna, request=vendor:gpt-6-luna, retry=gpt-6-luna", "model=vendor:gpt-6-luna, request=vendor:gpt-6-luna, retry=vendor:gpt-6-luna"},
		{"request alias is upstream prefix", "gpt-6", "gpt-6-luna", "model=gpt-6-luna, request=gpt-6, retry=gpt-6-luna", "model=gpt-6, request=gpt-6, retry=gpt-6"},
		{"unchanged model", "gpt-6-luna", "gpt-6-luna", "model=gpt-6-luna", "model=gpt-6-luna"},
		{"missing upstream model", "gpt-6-sol", "", "no available channel", "no available channel"},
	} {
		t.Run(test.name, func(t *testing.T) {
			info := &relaycommon.RelayInfo{OriginModelName: test.requested, ChannelMeta: &relaycommon.ChannelMeta{UpstreamModelName: test.upstream}}
			apiErr := types.WithOpenAIError(types.OpenAIError{Message: test.message, Type: "upstream_error", Code: "auth_unavailable"}, http.StatusServiceUnavailable)
			assert.Equal(t, test.want, service.ClientRelayError(apiErr, info).ToOpenAIError().Message)
			assert.Equal(t, test.message, apiErr.Error())
		})
	}
	assert.Nil(t, service.ClientRelayError(nil, nil))
	apiErr := types.NewError(errors.New("request validation failed"), types.ErrorCodeInvalidRequest)
	assert.Equal(t, "request validation failed", service.ClientRelayError(apiErr, nil).Error())
}

func TestMappedRelayStreamErrorUsesRequestedModel(t *testing.T) {
	for _, format := range []types.RelayFormat{types.RelayFormatOpenAI, types.RelayFormatClaude} {
		t.Run(string(format), func(t *testing.T) {
			recorder := httptest.NewRecorder()
			ctx, _ := gin.CreateTestContext(recorder)
			ctx.Request = httptest.NewRequest(http.MethodPost, "/stream", nil)
			helper.SetEventStreamHeaders(ctx)
			require.NoError(t, helper.PingData(ctx))
			apiErr := types.WithOpenAIError(types.OpenAIError{Message: "model=gpt-6-luna unavailable", Type: "upstream_error", Code: "auth_unavailable"}, http.StatusServiceUnavailable)
			info := &relaycommon.RelayInfo{OriginModelName: "gpt-6-sol", ChannelMeta: &relaycommon.ChannelMeta{UpstreamModelName: "gpt-6-luna", IsModelMapped: true}}
			helper.StreamErrorData(ctx, format, service.ClientRelayError(apiErr, info))
			assert.Equal(t, "text/event-stream", recorder.Header().Get("Content-Type"))
			assert.Contains(t, recorder.Body.String(), "model=gpt-6-sol unavailable")
			assert.NotContains(t, recorder.Body.String(), "gpt-6-luna")
			status, ok := common.GetContextKeyType[*relaycommon.StreamStatus](ctx, constant.ContextKeyResponseStreamStatus)
			require.True(t, ok)
			assert.Equal(t, http.StatusServiceUnavailable, status.OutcomeSnapshot().ErrorStatus)
			assert.Equal(t, "model=gpt-6-luna unavailable", apiErr.Error())
		})
	}
}

func TestMappedRelayHTTPErrorUsesRequestedModel(t *testing.T) {
	previousRetries, previousErrorLogs := common.RetryTimes, constant.ErrorLogEnabled
	common.RetryTimes, constant.ErrorLogEnabled = 0, true
	t.Cleanup(func() { common.RetryTimes, constant.ErrorLogEnabled = previousRetries, previousErrorLogs })
	fixture := newResponsesWSBillingTest(t, `tier("request", fixed(0.002))`, nil)
	require.NoError(t, model.DB.Model(fixture.channel).Update("model_mapping", `{"ws-billing":"gpt-6-luna"}`).Error)
	fixture.httpUpstream = func(w http.ResponseWriter, r *http.Request) {
		var request struct {
			Model string `json:"model"`
		}
		if assert.NoError(t, common.DecodeJson(r.Body, &request)) {
			assert.Equal(t, "gpt-6-luna", request.Model, "the channel mapping still applies upstream")
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusServiceUnavailable)
		_, _ = fmt.Fprint(w, `{"error":{"type":"upstream_error","code":"auth_unavailable","message":"auth_unavailable: no auth available (providers=codex, model=gpt-6-luna)"}}`)
	}
	request, err := http.NewRequest(http.MethodPost, fixture.gatewayURL+"/v1/responses", strings.NewReader(`{"model":"ws-billing","input":"hello"}`))
	require.NoError(t, err)
	request.Header.Set("Authorization", "Bearer sk-"+fixture.token.Key)
	request.Header.Set("Content-Type", "application/json")
	response, err := (&http.Client{Timeout: 3 * time.Second}).Do(request)
	require.NoError(t, err)
	defer response.Body.Close()
	var body struct {
		Error types.OpenAIError `json:"error"`
	}
	require.NoError(t, common.DecodeJson(response.Body, &body))
	require.NoError(t, response.Body.Close())
	select {
	case <-fixture.httpDone:
	case <-time.After(3 * time.Second):
		t.Fatal("mapped HTTP error request did not finish")
	}
	assert.Equal(t, http.StatusServiceUnavailable, response.StatusCode)
	assert.Equal(t, "auth_unavailable", body.Error.Code)
	assert.Equal(t, "upstream_error", body.Error.Type)
	assert.Contains(t, body.Error.Message, "model=ws-billing")
	assert.NotContains(t, body.Error.Message, "gpt-6-luna")
	var logs []model.Log
	require.NoError(t, model.LOG_DB.Where("token_id = ? AND type = ?", fixture.token.Id, model.LogTypeError).Find(&logs).Error)
	require.Len(t, logs, 1)
	assert.Equal(t, "status_code=503, auth_unavailable: no auth available (providers=codex, model=gpt-6-luna)", logs[0].Content)
	waitPerfCounters(t, 1)
}
