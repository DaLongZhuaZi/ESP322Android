package main

import (
	"os"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/cmd"
)

func main() {
	os.Exit(cmd.Execute())
}
