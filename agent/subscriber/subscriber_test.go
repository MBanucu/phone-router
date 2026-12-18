package subscriber

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/client"
	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/resolve"
	"github.com/coder/websocket"
)

const testToken = "subscriber-secret-token"

func newFakeDirectory(t *testing.T, handler func(http.ResponseWriter, *http.Request)) *httptest.Server {
	t.Helper()
	server := httptest.NewServer(http.HandlerFunc(handler))
	t.Cleanup(server.Close)
	return server
}

func TestRunAppliesFlipPersistsCacheAndAcksAfterFsync(t *testing.T) {
	dir := t.TempDir()
	cachePath := filepath.Join(dir, "services-cache.json")
	ackSeen := make(chan Ack, 1)
	serverDone := make(chan error, 1)
	serverFinished := make(chan struct{})

	directory := newFakeDirectory(t, func(w http.ResponseWriter, r *http.Request) {
		defer close(serverFinished)
		if r.URL.Path != "/_events" {
			http.NotFound(w, r)
			return
		}
		if got := r.Header.Get("Authorization"); got != "Bearer "+testToken {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		conn, err := websocket.Accept(w, r, nil)
		if err != nil {
			serverDone <- err
			return
		}
		defer conn.CloseNow()
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if err := readSubscribe(ctx, conn, "herdr"); err != nil {
			serverDone <- err
			return
		}
		if err := writeJSON(ctx, conn, map[string]any{
			"type": "subscribed", "services": []string{"herdr"},
		}); err != nil {
			serverDone <- err
			return
		}
		if err := writeJSON(ctx, conn, map[string]any{
			"type": "snapshot",
			"services": []map[string]any{{
				"service": "herdr", "generation": 1,
				"endpoint": "https://old.example.test", "provider": "cloudflare-quick",
				"issuedAt": int64(1_700_000_000_000), "expiresAt": int64(1_700_000_600_000),
				"health": "healthy", "candidates": []any{},
			}},
		}); err != nil {
			serverDone <- err
			return
		}
		if err := writeJSON(ctx, conn, map[string]any{
			"type": "endpoint.changed", "service": "herdr", "generation": 2,
			"endpoint": "https://rotated.example.test", "provider": "cloudflare-quick",
			"issuedAt": int64(1_700_000_001_000), "expiresAt": int64(1_700_000_601_000),
			"health": "healthy", "candidates": []any{},
			"seq": 9, "reason": "rotation", "handoverId": "handover-1",
			"ackRequired": true, "ackDeadline": int64(1_700_000_090_000),
		}); err != nil {
			serverDone <- err
			return
		}
		messageType, payload, err := conn.Read(ctx)
		if err != nil {
			serverDone <- err
			return
		}
		if messageType != websocket.MessageText {
			serverDone <- errors.New("ack frame must be text")
			return
		}
		var ackType struct {
			Type string `json:"type"`
		}
		if err := json.Unmarshal(payload, &ackType); err != nil || ackType.Type != "endpoint.ack" {
			serverDone <- errors.New("client did not send an endpoint.ack frame")
			return
		}
		var ack Ack
		if err := json.Unmarshal(payload, &ack); err != nil {
			serverDone <- err
			return
		}
		// The ACK is only allowed after the cache fsync, so the file must already hold generation 2.
		data, err := os.ReadFile(cachePath)
		if err != nil {
			serverDone <- err
			return
		}
		info, err := os.Stat(cachePath)
		if err != nil {
			serverDone <- err
			return
		}
		if info.Mode().Perm() != 0o600 {
			serverDone <- errors.New("cache file mode is not 0600")
			return
		}
		if strings.Contains(string(data), testToken) {
			serverDone <- errors.New("cache file leaked the token")
			return
		}
		view, err := LoadCache(cachePath, time.UnixMilli(1_700_000_000_500), DefaultStaleAfter)
		if err != nil {
			serverDone <- err
			return
		}
		entry, ok := view.Service("herdr")
		if !ok || entry.Generation != 2 || entry.Endpoint != "https://rotated.example.test" {
			serverDone <- errors.New("cache was not updated before ACK")
			return
		}
		ackSeen <- ack
	})

	sub, err := New(testConfig(directory.URL), Options{CachePath: cachePath})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	runDone := make(chan error, 1)
	go func() { runDone <- sub.Run(ctx) }()

	select {
	case ack := <-ackSeen:
		if ack.HandoverID != "handover-1" || ack.Service != "herdr" || ack.ActiveSessionsOnOld != 0 {
			t.Errorf("ack = %+v", ack)
		}
	case err := <-serverDone:
		if err != nil {
			t.Fatalf("server: %v", err)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("timed out waiting for endpoint.ack")
	}
	select {
	case <-serverFinished:
	case err := <-serverDone:
		t.Fatalf("server: %v", err)
	case <-time.After(2 * time.Second):
		t.Fatal("server did not observe the ACK")
	}
	select {
	case err := <-serverDone:
		t.Fatalf("server: %v", err)
	default:
	}
	cancel()
	select {
	case err := <-runDone:
		if err != nil && !errors.Is(err, context.Canceled) {
			t.Fatalf("Run: %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("Run did not stop after cancellation")
	}
}

func TestDuplicateAndStaleGenerationsAreIgnoredWithoutAckRegression(t *testing.T) {
	dir := t.TempDir()
	cachePath := filepath.Join(dir, "cache.json")
	acks := make(chan Ack, 4)
	serverDone := make(chan error, 1)
	serverFinished := make(chan struct{})

	directory := newFakeDirectory(t, func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/_events" {
			serverDone <- errors.New("unexpected path")
			close(serverFinished)
			return
		}
		if r.Header.Get("Authorization") != "Bearer "+testToken {
			serverDone <- errors.New("missing bearer token")
			close(serverFinished)
			return
		}
		defer close(serverFinished)
		conn, err := websocket.Accept(w, r, nil)
		if err != nil {
			serverDone <- err
			return
		}
		defer conn.CloseNow()
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if err := readSubscribe(ctx, conn, "herdr"); err != nil {
			serverDone <- err
			return
		}
		if err := writeJSON(ctx, conn, map[string]any{
			"type": "subscribed", "services": []string{"herdr"},
		}); err != nil {
			serverDone <- err
			return
		}
		if err := writeJSON(ctx, conn, map[string]any{
			"type": "snapshot",
			"services": []map[string]any{{
				"service": "herdr", "generation": 2,
				"endpoint": "https://two.example.test", "provider": "cloudflare-quick",
				"issuedAt": int64(1_700_000_000_000), "expiresAt": int64(1_700_000_600_000),
				"health": "healthy", "candidates": []any{},
			}},
		}); err != nil {
			serverDone <- err
			return
		}
		events := []map[string]any{
			{
				"type": "endpoint.changed", "service": "herdr", "generation": 2,
				"endpoint": "https://duplicate.example.test", "provider": "cloudflare-quick",
				"issuedAt": int64(1_700_000_000_000), "expiresAt": int64(1_700_000_600_000),
				"health": "healthy", "candidates": []any{},
				"seq": 5, "reason": "rotation", "handoverId": "duplicate-ack",
				"ackRequired": true, "ackDeadline": int64(1_700_000_090_000),
			},
			{
				"type": "endpoint.changed", "service": "herdr", "generation": 1,
				"endpoint": "https://old.example.test", "provider": "cloudflare-quick",
				"issuedAt": int64(1_699_999_000_000), "expiresAt": int64(1_700_000_600_000),
				"health": "healthy", "candidates": []any{},
				"seq": 6, "reason": "rotation", "handoverId": "stale-ack",
				"ackRequired": true, "ackDeadline": int64(1_700_000_090_000),
			},
			{
				"type": "endpoint.changed", "service": "herdr", "generation": 3,
				"endpoint": "https://three.example.test", "provider": "cloudflare-quick",
				"issuedAt": int64(1_700_000_002_000), "expiresAt": int64(1_700_000_602_000),
				"health": "healthy", "candidates": []any{},
				"seq": 7, "reason": "rotation", "handoverId": "handover-3",
				"ackRequired": true, "ackDeadline": int64(1_700_000_090_000),
			},
			{
				"type": "endpoint.changed", "service": "herdr", "generation": 1,
				"endpoint": "https://old-again.example.test", "provider": "cloudflare-quick",
				"issuedAt": int64(1_699_999_000_000), "expiresAt": int64(1_700_000_600_000),
				"health": "healthy", "candidates": []any{},
				"seq": 8, "reason": "rotation", "handoverId": "old-after-new",
				"ackRequired": true, "ackDeadline": int64(1_700_000_090_000),
			},
		}
		for _, event := range events {
			if err := writeJSON(ctx, conn, event); err != nil {
				serverDone <- err
				return
			}
		}
		messageType, payload, err := conn.Read(ctx)
		if err != nil {
			serverDone <- err
			return
		}
		if messageType != websocket.MessageText {
			serverDone <- errors.New("ack frame must be text")
			return
		}
		var ack Ack
		_ = json.Unmarshal(payload, &ack)
		acks <- ack
		readCtx, readCancel := context.WithTimeout(ctx, 150*time.Millisecond)
		defer readCancel()
		if _, extra, err := conn.Read(readCtx); err == nil {
			var unexpected Ack
			_ = json.Unmarshal(extra, &unexpected)
			serverDone <- fmt.Errorf("unexpected extra ACK %+v", unexpected)
			return
		}
	})

	sub, err := New(testConfig(directory.URL), Options{CachePath: cachePath})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	runDone := make(chan error, 1)
	go func() { runDone <- sub.Run(ctx) }()

	select {
	case ack := <-acks:
		if ack.HandoverID != "handover-3" || ack.Service != "herdr" {
			t.Fatalf("first ACK = %+v, want only handover-3", ack)
		}
	case err := <-serverDone:
		t.Fatalf("server: %v", err)
	case <-time.After(3 * time.Second):
		t.Fatal("timed out waiting for handover-3 ACK")
	}
	select {
	case <-serverFinished:
	case err := <-serverDone:
		t.Fatalf("server: %v", err)
	case <-time.After(2 * time.Second):
		t.Fatal("server did not finish duplicate check")
	}
	select {
	case err := <-serverDone:
		t.Fatalf("server: %v", err)
	default:
	}
	cancel()
	<-runDone
	view, err := LoadCache(cachePath, time.UnixMilli(1_700_000_000_500), DefaultStaleAfter)
	if err != nil {
		t.Fatalf("LoadCache: %v", err)
	}
	entry, ok := view.Service("herdr")
	if !ok || entry.Generation != 3 || entry.Endpoint != "https://three.example.test" {
		t.Fatalf("cache after stale/duplicate events = %+v ok=%v", entry, ok)
	}
}

func TestReconnectSnapshotReconcilesCache(t *testing.T) {
	dir := t.TempDir()
	cachePath := filepath.Join(dir, "cache.json")
	applied := make(chan Entry, 8)
	firstApplied := make(chan Entry, 1)
	var connections atomic.Int32
	serverDone := make(chan error, 4)

	directory := newFakeDirectory(t, func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/_events" {
			http.NotFound(w, r)
			return
		}
		conn, err := websocket.Accept(w, r, nil)
		if err != nil {
			serverDone <- err
			return
		}
		defer conn.CloseNow()
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		count := connections.Add(1)
		subscribe, err := readSubscribeFrame(ctx, conn)
		if err != nil {
			serverDone <- err
			return
		}
		if count == 1 {
			if err := writeJSON(ctx, conn, map[string]any{"type": "subscribed", "services": []string{"herdr"}}); err != nil {
				serverDone <- err
				return
			}
			if err := writeJSON(ctx, conn, map[string]any{
				"type": "snapshot",
				"services": []map[string]any{{
					"service": "herdr", "generation": 1,
					"endpoint": "https://one.example.test", "provider": "cloudflare-quick",
					"issuedAt": int64(1_700_000_000_000), "expiresAt": int64(1_700_000_600_000),
					"health": "healthy", "candidates": []any{},
				}},
			}); err != nil {
				serverDone <- err
				return
			}
			select {
			case entry := <-firstApplied:
				if entry.Generation != 1 {
					serverDone <- errors.New("first snapshot was not generation 1")
					return
				}
			case <-ctx.Done():
				serverDone <- ctx.Err()
				return
			}
			_ = conn.Close(websocket.StatusGoingAway, "simulate drop")
			return
		}
		if subscribe.Since["herdr"] != 1 {
			serverDone <- fmt.Errorf("reconnect since = %v, want herdr:1", subscribe.Since)
			return
		}
		if err := writeJSON(ctx, conn, map[string]any{"type": "subscribed", "services": []string{"herdr"}}); err != nil {
			serverDone <- err
			return
		}
		if err := writeJSON(ctx, conn, map[string]any{
			"type": "snapshot",
			"services": []map[string]any{{
				"service": "herdr", "generation": 3,
				"endpoint": "https://three.example.test", "provider": "cloudflare-quick",
				"issuedAt": int64(1_700_000_003_000), "expiresAt": int64(1_700_000_603_000),
				"health": "healthy", "candidates": []any{},
			}},
		}); err != nil {
			serverDone <- err
			return
		}
		<-ctx.Done()
	})

	sub, err := New(testConfig(directory.URL), Options{
		CachePath: cachePath,
		Backoff: client.Backoff{
			Initial: 5 * time.Millisecond, Max: 20 * time.Millisecond, Multiplier: 2, Jitter: 0,
		},
		OnApplied: func(entry Entry) {
			applied <- entry
			select {
			case firstApplied <- entry:
			default:
			}
		},
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	runDone := make(chan error, 1)
	go func() { runDone <- sub.Run(ctx) }()

	waitForAppliedGeneration(t, applied, 3)
	cancel()
	<-runDone
	view, err := LoadCache(cachePath, time.UnixMilli(1_700_000_000_500), DefaultStaleAfter)
	if err != nil {
		t.Fatalf("LoadCache: %v", err)
	}
	entry, ok := view.Service("herdr")
	if !ok || entry.Generation != 3 || entry.Endpoint != "https://three.example.test" {
		t.Fatalf("reconciled cache entry = %+v ok=%v", entry, ok)
	}
}

func TestPullFallbackPollsResolveWhenWSSDown(t *testing.T) {
	dir := t.TempDir()
	cachePath := filepath.Join(dir, "cache.json")
	var resolveHits atomic.Int32
	applied := make(chan Entry, 4)
	serverDone := make(chan error, 4)

	directory := newFakeDirectory(t, func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Path == "/_events":
			http.Error(w, "events unavailable", http.StatusServiceUnavailable)
		case r.URL.Path == "/_resolve/herdr":
			resolveHits.Add(1)
			if got := r.Header.Get("Authorization"); got != "Bearer "+testToken {
				serverDone <- errors.New("pull request missing bearer token")
				http.Error(w, "unauthorized", http.StatusUnauthorized)
				return
			}
			w.Header().Set("Content-Type", "application/json")
			_, _ = w.Write([]byte(`{"service":"herdr","provider":"cloudflare-quick",` +
				`"endpoint":"https://pulled.example.test","generation":2,` +
				`"issuedAt":1700000000000,"expiresAt":1700000600000,"health":"healthy",` +
				`"candidates":[]}`))
		default:
			http.NotFound(w, r)
		}
	})

	sub, err := New(testConfig(directory.URL), Options{
		CachePath:    cachePath,
		PollInterval: 10 * time.Millisecond,
		Backoff: client.Backoff{
			Initial: 120 * time.Millisecond, Max: time.Second, Multiplier: 2, Jitter: 0,
		},
		OnApplied: func(entry Entry) { applied <- entry },
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	runDone := make(chan error, 1)
	go func() { runDone <- sub.Run(ctx) }()

	waitForAppliedGeneration(t, applied, 2)
	deadline := time.Now().Add(2 * time.Second)
	for resolveHits.Load() < 2 && time.Now().Before(deadline) {
		time.Sleep(5 * time.Millisecond)
	}
	if resolveHits.Load() < 2 {
		t.Fatalf("pull fallback resolve hits = %d, want repeated polling while WSS is down", resolveHits.Load())
	}
	select {
	case err := <-serverDone:
		t.Fatalf("server: %v", err)
	default:
	}
	cancel()
	<-runDone
	view, err := LoadCache(cachePath, time.UnixMilli(1_700_000_000_500), DefaultStaleAfter)
	if err != nil {
		t.Fatalf("LoadCache: %v", err)
	}
	entry, ok := view.Service("herdr")
	if !ok || entry.Generation != 2 || entry.Endpoint != "https://pulled.example.test" {
		t.Fatalf("pulled cache entry = %+v ok=%v", entry, ok)
	}
}

func TestLoadCacheServesStaleEntryWithAgeWarningAndRefusesExpired(t *testing.T) {
	dir := t.TempDir()
	cachePath := filepath.Join(dir, "cache.json")
	now := time.UnixMilli(1_700_000_000_000)
	store, err := newStore(cachePath, func() time.Time { return now })
	if err != nil {
		t.Fatalf("newStore: %v", err)
	}
	entry := Entry{
		Service: "herdr", Provider: "cloudflare-quick", Endpoint: "https://one.example.test",
		Generation: 4, IssuedAt: now.UnixMilli(), ExpiresAt: now.Add(10 * time.Minute).UnixMilli(),
		Health: "healthy", Candidates: []resolve.Candidate{},
	}
	if _, err := store.applyLookup(entry.Lookup()); err != nil {
		t.Fatalf("applyLookup: %v", err)
	}

	view, err := LoadCache(cachePath, now.Add(2*time.Minute), time.Minute)
	if err != nil {
		t.Fatalf("LoadCache: %v", err)
	}
	if !view.Stale {
		t.Fatal("view should be marked stale after the freshness window")
	}
	if view.Age < 2*time.Minute || view.Age > 2*time.Minute+time.Second {
		t.Errorf("Age = %s, want about 2m", view.Age)
	}
	if len(view.Warnings) == 0 || !strings.Contains(view.Warnings[0], "stale") {
		t.Errorf("Warnings = %v, want stale age warning", view.Warnings)
	}
	served, ok := view.Service("herdr")
	if !ok || served.Generation != 4 {
		t.Fatalf("stale but unexpired cache should still be served: %+v ok=%v", served, ok)
	}

	expiredView, err := LoadCache(cachePath, now.Add(11*time.Minute), time.Minute)
	if err != nil {
		t.Fatalf("LoadCache expired: %v", err)
	}
	if _, ok := expiredView.Service("herdr"); ok {
		t.Fatal("expired cache entry must fail closed")
	}
}

func TestDaemonWarnsWhenStartingFromStaleCache(t *testing.T) {
	dir := t.TempDir()
	cachePath := filepath.Join(dir, "cache.json")
	now := time.UnixMilli(1_700_000_000_000)
	store, err := newStore(cachePath, func() time.Time { return now })
	if err != nil {
		t.Fatalf("newStore: %v", err)
	}
	entry := Entry{
		Service: "herdr", Provider: "cloudflare-quick", Endpoint: "https://one.example.test",
		Generation: 1, IssuedAt: now.UnixMilli(), ExpiresAt: now.Add(10 * time.Minute).UnixMilli(),
		Health: "healthy", Candidates: []resolve.Candidate{},
	}
	if _, err := store.applyLookup(entry.Lookup()); err != nil {
		t.Fatalf("applyLookup: %v", err)
	}
	directory := newFakeDirectory(t, func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "down", http.StatusServiceUnavailable)
	})
	warning := make(chan string, 4)
	sub, err := New(testConfig(directory.URL), Options{
		CachePath:  cachePath,
		StaleAfter: time.Minute,
		Backoff: client.Backoff{
			Initial: 10 * time.Millisecond, Max: 20 * time.Millisecond, Multiplier: 2, Jitter: 0,
		},
		Now:       func() time.Time { return now.Add(2 * time.Minute) },
		OnWarning: func(message string) { warning <- message },
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	runDone := make(chan error, 1)
	go func() { runDone <- sub.Run(ctx) }()
	select {
	case message := <-warning:
		if !strings.Contains(message, "stale") || !strings.Contains(message, "2m") {
			t.Fatalf("warning = %q, want stale age warning", message)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for stale cache warning")
	}
	cancel()
	<-runDone
}

func TestSnapshotIgnoresLowerGenerationAndDropsAbsentService(t *testing.T) {
	dir := t.TempDir()
	cachePath := filepath.Join(dir, "cache.json")
	now := time.UnixMilli(1_700_000_000_000)
	store, err := newStore(cachePath, func() time.Time { return now })
	if err != nil {
		t.Fatalf("newStore: %v", err)
	}
	high := Entry{
		Service: "herdr", Provider: "cloudflare-quick", Endpoint: "https://high.example.test",
		Generation: 5, IssuedAt: now.UnixMilli(), ExpiresAt: now.Add(10 * time.Minute).UnixMilli(),
		Health: "healthy", Candidates: []resolve.Candidate{},
	}
	if _, err := store.applySnapshot([]SnapshotService{{
		Service: high.Service, Generation: high.Generation, Endpoint: high.Endpoint,
		Provider: high.Provider, IssuedAt: high.IssuedAt, ExpiresAt: high.ExpiresAt,
		Health: high.Health, Candidates: high.Candidates,
	}}); err != nil {
		t.Fatalf("applySnapshot high: %v", err)
	}
	lower := high
	lower.Generation = 3
	lower.Endpoint = "https://lower.example.test"
	result, err := store.applySnapshot([]SnapshotService{{
		Service: lower.Service, Generation: lower.Generation, Endpoint: lower.Endpoint,
		Provider: lower.Provider, IssuedAt: lower.IssuedAt, ExpiresAt: lower.ExpiresAt,
		Health: lower.Health, Candidates: lower.Candidates,
	}})
	if err != nil || result.Applied {
		t.Fatalf("lower snapshot result=%+v err=%v, want ignored", result, err)
	}
	view := store.view(now, DefaultStaleAfter)
	entry, ok := view.Service("herdr")
	if !ok || entry.Generation != 5 || entry.Endpoint != "https://high.example.test" {
		t.Fatalf("after lower snapshot = %+v ok=%v", entry, ok)
	}
	if result, err := store.applySnapshot([]SnapshotService{{
		Service: "herdr", Generation: 0,
	}}); err != nil || !result.Applied {
		t.Fatalf("absent snapshot result=%+v err=%v, want removal", result, err)
	}
	if _, ok := store.view(now, DefaultStaleAfter).Service("herdr"); ok {
		t.Fatal("absent snapshot generation 0 did not drop the cached endpoint")
	}
}

func waitForAppliedGeneration(t *testing.T, applied <-chan Entry, generation int64) {
	t.Helper()
	deadline := time.After(3 * time.Second)
	for {
		select {
		case entry := <-applied:
			if entry.Generation == generation {
				return
			}
		case <-deadline:
			t.Fatalf("timed out waiting for applied generation %d", generation)
		}
	}
}

type subscribeFrame struct {
	Services []string         `json:"services"`
	Since    map[string]int64 `json:"since"`
}

func readSubscribe(ctx context.Context, conn *websocket.Conn, service string) error {
	frame, err := readSubscribeFrame(ctx, conn)
	if err != nil {
		return err
	}
	if len(frame.Services) != 1 || frame.Services[0] != service {
		return errors.New("subscribe did not request the configured service")
	}
	return nil
}

func readSubscribeFrame(ctx context.Context, conn *websocket.Conn) (subscribeFrame, error) {
	messageType, payload, err := conn.Read(ctx)
	if err != nil {
		return subscribeFrame{}, err
	}
	if messageType != websocket.MessageText {
		return subscribeFrame{}, errors.New("subscribe frame must be text")
	}
	var frame subscribeFrame
	if err := json.Unmarshal(payload, &frame); err != nil {
		return subscribeFrame{}, err
	}
	return frame, nil
}

func writeJSON(ctx context.Context, conn *websocket.Conn, value any) error {
	payload, err := json.Marshal(value)
	if err != nil {
		return err
	}
	return conn.Write(ctx, websocket.MessageText, payload)
}

func testConfig(directoryURL string) config.Config {
	return config.Config{
		DirectoryURL: directoryURL,
		GadgetID:     "laptop-subscriber",
		Services: []config.Service{{
			Name: "herdr", LocalPort: 7681, Provider: "cloudflare-quick",
		}},
		Token: config.Token(testToken),
	}
}
