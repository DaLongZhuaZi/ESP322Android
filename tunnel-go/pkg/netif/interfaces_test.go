package netif

import (
	"testing"

	"tailscale.com/net/netmon"
)

func TestSetInterfacesAndNetmonIntegration(t *testing.T) {
	Install()

	SetInterfaces([]InterfaceSpec{
		{
			Name:     "wlan0",
			Index:    10,
			Up:       true,
			Loopback: false,
			Addrs:    []string{"192.168.5.110/24", "fe80::1/64"},
		},
	})
	defer SetInterfaces(nil)

	if got := Count(); got != 1 {
		t.Fatalf("Count() = %d, want 1", got)
	}

	ifList, err := netmon.GetInterfaceList()
	if err != nil {
		t.Fatalf("netmon.GetInterfaceList() failed: %v", err)
	}
	if len(ifList) < 2 {
		t.Fatalf("expected wlan0 + auto-appended lo, got %d interfaces", len(ifList))
	}

	var foundWlan, foundLo bool
	for _, ni := range ifList {
		addrs, err := ni.Addrs()
		if err != nil {
			t.Fatalf("iface %s Addrs() failed: %v", ni.Name, err)
		}
		if ni.Name == "wlan0" && ni.IsUp() && !ni.IsLoopback() && len(addrs) == 2 {
			foundWlan = true
		}
		if ni.Name == "lo" && ni.IsUp() && ni.IsLoopback() && len(addrs) >= 1 {
			foundLo = true
		}
	}
	if !foundWlan || !foundLo {
		t.Fatalf("interface lookup mismatch: foundWlan=%v foundLo=%v", foundWlan, foundLo)
	}
}

func TestFallbackNeverErrorsOnEmpty(t *testing.T) {
	Install()
	SetInterfaces(nil)

	ifList, err := netmon.GetInterfaceList()
	if err != nil {
		t.Fatalf("expected no error when fallback active, got: %v", err)
	}
	if len(ifList) == 0 {
		t.Fatal("expected at least loopback interface in fallback")
	}
}
