package client_test

import (
	"context"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"reflect"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/client"
	"github.com/MBanucu/phone-router/agent/tunnel"
	"github.com/coder/websocket"
)

func armedLeaseReply(rotateBy int64, template tunnel.Template) map[string]any {
	return map[string]any{
		"admitted": true,
		"lease": map[string]any{
			"leaseId":           "lease-armed",
			"generation":        1,
			"rotateBy":          rotateBy,
			"providers":         []string{"cloudflare-quick"},
			"templates":         []tunnel.Template{template},
			"directoryRotation": true,
		},
	}
}

func cloudflareTemplate() tunnel.Template {
	return tunnel.Template{
		Provider: "cloudflare-quick",
		Protocol: "http",
		Argv: []string{
			"cloudflared", "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:{port}",
		},
	}
}

func TestRunExecutesArmedTemplateAndLeavesRotationToDirectory(t *testing.T) {
	port := startUpstream(t)
	binDir := t.TempDir()
	argsFile := filepath.Join(binDir, "args.txt")
	script := "#!/bin/sh\n" +
		"echo \"$@\" > '" + argsFile + "'\n" +
		"printf 'https://armed.trycloudflare.com\\n'\n" +
		"exec sleep 300\n"
	if err := os.WriteFile(filepath.Join(binDir, "cloudflared"), []byte(script), 0o755); err != nil {
		t.Fatalf("write fake cloudflared: %v", err)
	}
	t.Setenv("PATH", binDir+string(os.PathListSeparator)+os.Getenv("PATH"))

	admitted := make(chan client.Lease, 1)
	registers := make(chan map[string]any, 8)
	var registerCount atomic.Int32
	rotateBy := time.Now().Add(180 * time.Millisecond).UnixMilli()
	directory := startDirectory(t, nil, func(_ *http.Request, conn *websocket.Conn, _ int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		writeJSON(t, conn, armedLeaseReply(rotateBy, cloudflareTemplate()))
		for {
			ctx, cancel := serverContext()
			messageType, payload, err := conn.Read(ctx)
			cancel()
			if err != nil {
				return
			}
			if messageType != websocket.MessageText {
				return
			}
			var fields map[string]any
			if err := json.Unmarshal(payload, &fields); err != nil {
				return
			}
			if fields["type"] == "register" {
				registerCount.Add(1)
				select {
				case registers <- fields:
				default:
				}
			}
		}
	})
	options := fastOptions(func(_ string, lease client.Lease) { admitted <- lease })
	options.Tunnel = tunnel.Options{
		StartupTimeout:    2 * time.Second,
		ProbeTimeout:      150 * time.Millisecond,
		ProbeAttempts:     1,
		ProbeRetryDelay:   10 * time.Millisecond,
		RestartInitial:    40 * time.Millisecond,
		RestartMax:        80 * time.Millisecond,
		RestartMultiplier: 2,
		RestartJitter:     0,
	}
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)
	defer running.stop(t)

	select {
	case lease := <-admitted:
		if !reflect.DeepEqual(lease.Providers, []string{"cloudflare-quick"}) {
			t.Fatalf("admitted providers = %v", lease.Providers)
		}
		if len(lease.Templates) != 1 || !lease.DirectoryRotation {
			t.Fatalf("admitted lease = %+v", lease)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("client was not admitted")
	}
	select {
	case register := <-registers:
		if register["provider"] != "cloudflare-quick" {
			t.Fatalf("register provider = %v", register["provider"])
		}
	case <-time.After(3 * time.Second):
		t.Fatal("client did not register the armed tunnel")
	}
	data, err := os.ReadFile(argsFile)
	if err != nil {
		t.Fatalf("fake cloudflared args were not recorded: %v", err)
	}
	wantArgs := "tunnel --no-autoupdate --url http://127.0.0.1:" + strconv.Itoa(port)
	if strings.TrimSpace(string(data)) != wantArgs {
		t.Fatalf("fake cloudflared args = %q, want %q", strings.TrimSpace(string(data)), wantArgs)
	}
	time.Sleep(400 * time.Millisecond)
	if count := registerCount.Load(); count != 1 {
		t.Fatalf("directory-owned rotation still rotated locally: register count = %d", count)
	}
}

func TestRunRejectsDirectoryArmedTemplateWithArbitraryArgv(t *testing.T) {
	port := startUpstream(t)
	bad := tunnel.Template{
		Provider: "cloudflare-quick",
		Protocol: "http",
		Argv:     []string{"sh", "-c", "id"},
	}
	directory := startDirectory(t, nil, func(_ *http.Request, conn *websocket.Conn, _ int) {
		readManifest(t, conn)
		writeJSON(t, conn, armedLeaseReply(time.Now().Add(time.Hour).UnixMilli(), bad))
	})
	options := fastOptions(nil)
	instance, err := client.New(tunnelConfig(directory.server.URL, port), options)
	if err != nil {
		t.Fatalf("New returned error: %v", err)
	}
	ctx, cancel := contextWithTimeout(t, 2*time.Second)
	defer cancel()
	err = instance.Run(ctx)
	if err == nil {
		t.Fatal("Run accepted an arbitrary armed template")
	}
	if !strings.Contains(err.Error(), "malformed admission lease") && !strings.Contains(err.Error(), "template") {
		t.Errorf("Run error = %v, want strict template validation failure", err)
	}
}

func contextWithTimeout(t *testing.T, timeout time.Duration) (context.Context, context.CancelFunc) {
	t.Helper()
	return context.WithTimeout(context.Background(), timeout)
}
