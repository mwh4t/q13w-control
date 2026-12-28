//go:build linux

package main

import (
	"context"
	"fmt"
	"syscall"
	"time"
	"unsafe"
)

func dialL2CAPContext(ctx context.Context, psm uint16, bdaddrLE [6]byte, timeout time.Duration) (int, error) {
	fd, err := socketL2CAP()
	if err != nil {
		return -1, fmt.Errorf("dial socket psm 0x%04x: %w", psm, err)
	}
	if err := syscall.SetNonblock(fd, true); err != nil {
		_ = syscall.Close(fd)
		return -1, fmt.Errorf("setnonblock psm 0x%04x: %w", psm, err)
	}

	sa := makeSockaddrL2(psm, bdaddrLE)
	_, _, errno := syscall.Syscall(syscall.SYS_CONNECT, uintptr(fd), uintptr(unsafe.Pointer(&sa[0])), uintptr(len(sa)))
	if errno != 0 && errno != syscall.EINPROGRESS {
		_ = syscall.Close(fd)
		return -1, fmt.Errorf("connect psm 0x%04x: %w", psm, errno)
	}

	if errno == syscall.EINPROGRESS {
		epfd, err := syscall.EpollCreate1(0)
		if err != nil {
			_ = syscall.Close(fd)
			return -1, fmt.Errorf("epoll create: %w", err)
		}
		defer syscall.Close(epfd)

		ev := syscall.EpollEvent{
			Events: syscall.EPOLLOUT | syscall.EPOLLERR | syscall.EPOLLHUP,
			Fd:     int32(fd),
		}
		if err := syscall.EpollCtl(epfd, syscall.EPOLL_CTL_ADD, fd, &ev); err != nil {
			_ = syscall.Close(fd)
			return -1, fmt.Errorf("epoll ctl: %w", err)
		}

		deadline := time.Now().Add(timeout)
		events := make([]syscall.EpollEvent, 1)
		for {
			if err := ctx.Err(); err != nil {
				_ = syscall.Close(fd)
				return -1, err
			}
			rem := time.Until(deadline)
			if rem <= 0 {
				_ = syscall.Close(fd)
				return -1, fmt.Errorf("connect psm 0x%04x timeout", psm)
			}
			waitMs := int(rem.Milliseconds())
			if waitMs > 200 {
				waitMs = 200
			}
			if waitMs < 1 {
				waitMs = 1
			}
			n, err := syscall.EpollWait(epfd, events, waitMs)
			if err != nil {
				if err == syscall.EINTR {
					continue
				}
				_ = syscall.Close(fd)
				return -1, fmt.Errorf("epoll wait: %w", err)
			}
			if n > 0 {
				break
			}
		}

		soErr, err := syscall.GetsockoptInt(fd, syscall.SOL_SOCKET, syscall.SO_ERROR)
		if err != nil {
			_ = syscall.Close(fd)
			return -1, fmt.Errorf("getsockopt SO_ERROR: %w", err)
		}
		if soErr != 0 {
			_ = syscall.Close(fd)
			return -1, fmt.Errorf("connect psm 0x%04x: %w", psm, syscall.Errno(soErr))
		}
	}

	if err := syscall.SetNonblock(fd, false); err != nil {
		_ = syscall.Close(fd)
		return -1, fmt.Errorf("clear nonblock psm 0x%04x: %w", psm, err)
	}
	setSendTimeout(fd, 2*time.Second)
	return fd, nil
}
