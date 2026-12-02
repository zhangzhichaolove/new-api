package common

import (
	"strings"
	"unicode"
	"unicode/utf8"
)

var (
	// OpenAIResponseOnlyModels is a list of models that are only available for OpenAI responses.
	OpenAIResponseOnlyModels = []string{
		"o3-pro",
		"o3-deep-research",
		"o4-mini-deep-research",
	}
	ImageGenerationModels = []string{
		"dall-e-3",
		"dall-e-2",
		"prefix:dall-e", // Deprecated upstream models; retained for compatible routes.
		"gpt-image-",
		"qwen-image",
		"z-image",
		"wan2.7-image-pro",
		"wan2.7-image",
		"wan2.6-image",
		"wan2.6-t2i",
		"wan2.5-t2i-preview",
		"wan2.2-t2i-flash",
		"wan2.2-t2i-plus",
		"wanx2.1-t2i-turbo",
		"wanx2.1-t2i-plus",
		"wanx2.0-t2i-turbo",
		"prefix:imagen-",
		"flux-",
		"flux.1-",
	}
)

func IsOpenAIResponseOnlyModel(modelName string) bool {
	for _, m := range OpenAIResponseOnlyModels {
		if strings.Contains(modelName, m) {
			return true
		}
	}
	return false
}

func IsImageGenerationModel(modelName string) bool {
	modelName = strings.ToLower(modelName)
	for _, m := range ImageGenerationModels {
		if prefix, ok := strings.CutPrefix(m, "prefix:"); ok {
			if strings.HasPrefix(modelName, prefix) {
				return true
			}
			continue
		}
		if strings.Contains(modelName, m) {
			return true
		}
	}
	return false
}

// ModelErrorForClient restores the requested model in an upstream error without
// rewriting names that merely contain the upstream model as a substring.
func ModelErrorForClient(message, requestedModel, upstreamModel string) string {
	if requestedModel == "" || upstreamModel == "" || requestedModel == upstreamModel {
		return message
	}
	var result strings.Builder
	cursor, search := 0, 0
	requestedAt := -1
	if strings.Contains(requestedModel, upstreamModel) {
		requestedAt = strings.Index(message, requestedModel)
	}
	for search < len(message) {
		offset := strings.Index(message[search:], upstreamModel)
		if offset < 0 {
			break
		}
		start := search + offset
		if requestedAt >= 0 && requestedAt <= start {
			// An existing request alias must not be mapped a second time.
			search = requestedAt + len(requestedModel)
			requestedAt = strings.Index(message[search:], requestedModel)
			if requestedAt >= 0 {
				requestedAt += search
			}
			continue
		}
		end := start + len(upstreamModel)
		search = end
		before, _ := utf8.DecodeLastRuneInString(message[:start])
		after, _ := utf8.DecodeRuneInString(message[end:])
		if after == '.' {
			// A sentence-ending dot is punctuation, but .1/.preview are model suffixes.
			after, _ = utf8.DecodeRuneInString(strings.TrimLeft(message[end:], "."))
		}
		wholeModel := true
		for _, adjacent := range [...]rune{before, after} {
			if unicode.IsLetter(adjacent) || unicode.IsNumber(adjacent) || strings.ContainsRune("_.-", adjacent) {
				wholeModel = false
				break
			}
		}
		if !wholeModel {
			continue
		}
		result.WriteString(message[cursor:start])
		result.WriteString(requestedModel)
		cursor = end
	}
	if cursor == 0 {
		return message
	}
	result.WriteString(message[cursor:])
	return result.String()
}
