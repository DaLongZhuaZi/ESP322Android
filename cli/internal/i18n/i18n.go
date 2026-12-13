// Package i18n 提供 espbridge CLI 与 TUI 的中英文双语本地化支持。
package i18n

import (
	"embed"
	"encoding/json"
	"fmt"
	"os"
	"strings"
	"sync"
)

//go:embed locales/*.json
var localeFS embed.FS

const (
	LangZH = "zh-CN"
	LangEN = "en-US"
)

var (
	mu       sync.RWMutex
	curLang  = LangZH
	catalogs = map[string]map[string]string{}
)

func init() {
	for _, lang := range []string{LangZH, LangEN} {
		raw, err := localeFS.ReadFile("locales/" + lang + ".json")
		if err != nil {
			panic(fmt.Sprintf("加载内置语言包 %s 失败: %v", lang, err))
		}
		var m map[string]string
		if err := json.Unmarshal(raw, &m); err != nil {
			panic(fmt.Sprintf("解析内置语言包 %s 失败: %v", lang, err))
		}
		catalogs[lang] = m
	}
}

// Supported 返回当前支持的标准语言标识列表。
func Supported() []string {
	return []string{LangZH, LangEN}
}

// Normalize 将用户输入或系统区域字符串归一化为受支持的语言代码；无法识别时返回空字符串。
func Normalize(code string) string {
	s := strings.ToLower(strings.TrimSpace(code))
	if s == "" {
		return ""
	}
	// 去除 POSIX Locale 后缀（如 en_US.UTF-8）
	if idx := strings.IndexByte(s, '.'); idx > 0 {
		s = s[:idx]
	}
	s = strings.ReplaceAll(s, "_", "-")
	switch {
	case s == "zh" || strings.HasPrefix(s, "zh-"):
		return LangZH
	case s == "en" || strings.HasPrefix(s, "en-"):
		return LangEN
	default:
		return ""
	}
}

// Resolve 按优先级解析有效语言：显式参数 > ESPBRIDGE_LANG > 配置文件 > 系统环境变量 > 默认 zh-CN。
func Resolve(flagLang, cfgLang string) string {
	if l := Normalize(flagLang); l != "" {
		return l
	}
	if l := Normalize(os.Getenv("ESPBRIDGE_LANG")); l != "" {
		return l
	}
	if l := Normalize(cfgLang); l != "" {
		return l
	}
	for _, envKey := range []string{"LC_ALL", "LC_MESSAGES", "LANG"} {
		if l := Normalize(os.Getenv(envKey)); l != "" {
			return l
		}
	}
	return LangZH
}

// SetLang 切换当前全局语言；传入无法识别的值时保持原样并返回 false。
func SetLang(code string) bool {
	norm := Normalize(code)
	if norm == "" {
		return false
	}
	mu.Lock()
	curLang = norm
	mu.Unlock()
	return true
}

// Current 返回当前激活的语言标识。
func Current() string {
	mu.RLock()
	defer mu.RUnlock()
	return curLang
}

// Toggle 在 zh-CN 与 en-US 之间热切换并返回新语言标识。
func Toggle() string {
	mu.Lock()
	defer mu.Unlock()
	if curLang == LangZH {
		curLang = LangEN
	} else {
		curLang = LangZH
	}
	return curLang
}

// T 获取当前语言对应的本地化模板并用参数格式化；缺失时回退中文，再缺失则返回 key 本身。
func T(key string, args ...any) string {
	mu.RLock()
	lang := curLang
	mu.RUnlock()

	tmpl := ""
	if cat, ok := catalogs[lang]; ok {
		tmpl = cat[key]
	}
	if tmpl == "" && lang != LangZH {
		tmpl = catalogs[LangZH][key]
	}
	if tmpl == "" {
		return key
	}
	if len(args) > 0 {
		return fmt.Sprintf(tmpl, args...)
	}
	return tmpl
}
