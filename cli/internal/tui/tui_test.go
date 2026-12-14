package tui

import (
	"path/filepath"
	"strings"
	"testing"

	tea "github.com/charmbracelet/bubbletea"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
)

func TestTUIHeadlessStateTransitionsAndI18nHotToggle(t *testing.T) {
	t.Setenv("ESPBRIDGE_CONFIG", filepath.Join(t.TempDir(), "cfg.json"))
	i18n.SetLang(i18n.LangZH)
	defer i18n.SetLang(i18n.LangZH)

	m := NewModel("auto", "")
	next, _ := m.Update(tea.WindowSizeMsg{Width: 120, Height: 34})
	model := next.(AppModel)

	zhView := model.View()
	if !strings.Contains(zhView, "ESPBridge 桌面工作台") || !strings.Contains(zhView, "节点与设备") {
		t.Fatalf("初始中文视图渲染缺失预期文案:\n%s", zhView)
	}

	// 热切换语言 L
	next, _ = model.Update(tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune{'L'}})
	model = next.(AppModel)
	enView := model.View()
	if !strings.Contains(enView, "ESPBridge Workbench") || !strings.Contains(enView, "Nodes & Devices") {
		t.Fatalf("按 L 热切换英文视图异常:\n%s", enView)
	}

	// 切换 Tab 2 -> 3 -> 4
	next, _ = model.Update(tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune{'2'}})
	model = next.(AppModel)
	if model.activeTab != TabSerial {
		t.Fatalf("期望 TabSerial，实际=%v", model.activeTab)
	}

	next, _ = model.Update(tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune{'3'}})
	model = next.(AppModel)
	if model.activeTab != TabFlash {
		t.Fatalf("期望 TabFlash，实际=%v", model.activeTab)
	}

	next, _ = model.Update(tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune{'4'}})
	model = next.(AppModel)
	if model.activeTab != TabMaint {
		t.Fatalf("期望 TabMaint，实际=%v", model.activeTab)
	}

	// 注入分区列表并测试高危擦除确认框拦截与取消
	next, _ = model.Update(partitionsResultMsg{
		parts: []client.PartitionEntry{
			{Label: "otadata", TypeName: "data", SubtypeName: "ota", Offset: 0x410000, Size: 8192},
		},
	})
	model = next.(AppModel)

	next, _ = model.Update(tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune{'e'}})
	model = next.(AppModel)
	if !model.confirmEraseModal {
		t.Fatalf("按 e 后应弹出确认擦除弹窗")
	}
	modalView := model.View()
	if !strings.Contains(modalView, "Destructive Action Confirmation") || !strings.Contains(modalView, "otadata") {
		t.Fatalf("危险确认框内容异常:\n%s", modalView)
	}

	next, _ = model.Update(tea.KeyMsg{Type: tea.KeyEsc})
	model = next.(AppModel)
	if model.confirmEraseModal {
		t.Fatalf("按 Esc 后应取消确认弹窗")
	}

	// 帮助浮层
	next, _ = model.Update(tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune{'?'}})
	model = next.(AppModel)
	if !model.showHelp {
		t.Fatalf("按 ? 应开启帮助浮层")
	}
	next, _ = model.Update(tea.KeyMsg{Type: tea.KeyEsc})
	model = next.(AppModel)

	// 鼠标点击第 3 个 Tab 区域 (x=45, y=1)
	next, _ = model.Update(tea.MouseMsg{X: 45, Y: 1, Button: tea.MouseButtonLeft, Action: tea.MouseActionPress})
	model = next.(AppModel)
	if model.activeTab != TabFlash {
		t.Fatalf("鼠标点击应切换到 TabFlash，实际=%v", model.activeTab)
	}

	// 刷写二次确认弹窗测试（切到自定义单文件模式，输入有效偏移文件对）
	model.flashModeIDF = false
	model.flashPathIn.SetValue("0x410000 app.bin")
	model.flashFocus = 1
	next, _ = model.Update(tea.KeyMsg{Type: tea.KeyEnter})
	model = next.(AppModel)
	if !model.confirmFlashModal || model.flashRegionCount != 1 {
		t.Fatalf("按 Enter 应触发刷写确认框且区域数为 1: modal=%v count=%d err=%s", model.confirmFlashModal, model.flashRegionCount, model.errMsg)
	}
	if !strings.Contains(model.View(), "Confirm Firmware Flash") {
		t.Fatalf("刷写确认框文案未渲染:\n%s", model.View())
	}
	next, _ = model.Update(tea.KeyMsg{Type: tea.KeyEsc})
	model = next.(AppModel)
	if model.confirmFlashModal {
		t.Fatalf("Esc 应关闭刷写确认弹窗")
	}

	// 聚焦编辑态底部栏提示
	next, _ = model.Update(tea.KeyMsg{Type: tea.KeyUp})
	model = next.(AppModel)
	if !strings.Contains(model.View(), "[EDITING]") {
		t.Fatalf("聚焦输入框时底部应显示 [EDITING] 提示:\n%s", model.View())
	}
}
