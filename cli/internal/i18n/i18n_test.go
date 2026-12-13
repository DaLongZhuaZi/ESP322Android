package i18n

import (
	"strings"
	"testing"
)

func TestLocaleKeysAligned(t *testing.T) {
	zh := catalogs[LangZH]
	en := catalogs[LangEN]
	if len(zh) == 0 || len(en) == 0 {
		t.Fatalf("语言包不能为空: zh=%d en=%d", len(zh), len(en))
	}
	for k, v := range zh {
		if strings.TrimSpace(v) == "" {
			t.Errorf("zh-CN 键 %q 值为空", k)
		}
		if _, ok := en[k]; !ok {
			t.Errorf("en-US 缺少键 %q", k)
		}
	}
	for k, v := range en {
		if strings.TrimSpace(v) == "" {
			t.Errorf("en-US 键 %q 值为空", k)
		}
		if _, ok := zh[k]; !ok {
			t.Errorf("zh-CN 缺少多余键 %q", k)
		}
	}
}

func TestNormalizeAndResolve(t *testing.T) {
	cases := []struct {
		in   string
		want string
	}{
		{"zh", LangZH},
		{"zh-CN", LangZH},
		{"zh_CN.UTF-8", LangZH},
		{"en", LangEN},
		{"en-US", LangEN},
		{"en_GB.UTF-8", LangEN},
		{"fr-FR", ""},
	}
	for _, tc := range cases {
		if got := Normalize(tc.in); got != tc.want {
			t.Errorf("Normalize(%q)=%q, want=%q", tc.in, got, tc.want)
		}
	}

	t.Setenv("ESPBRIDGE_LANG", "en-US")
	if got := Resolve("", "zh-CN"); got != LangEN {
		t.Fatalf("环境变量应优先于配置文件: got=%s", got)
	}
	if got := Resolve("zh-CN", "en-US"); got != LangZH {
		t.Fatalf("显式参数应优先于环境变量: got=%s", got)
	}
}

func TestToggleAndFormat(t *testing.T) {
	SetLang(LangZH)
	if !strings.Contains(T("cli.pair.ok", "N1", "full-control"), "配对成功") {
		t.Fatalf("中文模板格式化异常: %s", T("cli.pair.ok", "N1", "full-control"))
	}
	next := Toggle()
	if next != LangEN {
		t.Fatalf("期望切换至 en-US，实际=%s", next)
	}
	if !strings.Contains(T("cli.pair.ok", "N1", "full-control"), "Paired successfully") {
		t.Fatalf("英文模板格式化异常: %s", T("cli.pair.ok", "N1", "full-control"))
	}
	SetLang(LangZH)
}
