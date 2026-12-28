//go:build !linux

package main

import (
	"context"
	"fmt"
	"time"
)

func dialL2CAPContext(_ context.Context, psm uint16, _ [6]byte, _ time.Duration) (int, error) {
	return -1, fmt.Errorf("l2cap not supported on this os (psm 0x%04x)", psm)
}
