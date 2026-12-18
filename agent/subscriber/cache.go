package subscriber

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"slices"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/MBanucu/phone-router/agent/resolve"
)

const (
	// DefaultStaleAfter is the cache freshness window before age warnings start.
	DefaultStaleAfter = 60 * time.Second

	cacheVersion     = 1
	maxCacheBytes    = 1 << 20
	maxCacheServices = 256
	cacheFileMode    = 0o600
	cacheDirMode     = 0o700
	cacheMessageType = "endpoint.ack"
)

// Ack is the wire endpoint.ack receipt sent after a flip is applied to the cache.
type Ack struct {
	Type                string `json:"type"`
	HandoverID          string `json:"handoverId"`
	Service             string `json:"service"`
	ActiveSessionsOnOld int    `json:"activeSessionsOnOld"`
}

// Entry is one cached service endpoint. It never includes the bearer token.
type Entry struct {
	Service    string              `json:"service"`
	Provider   string              `json:"provider"`
	Endpoint   string              `json:"endpoint"`
	Generation int64               `json:"generation"`
	IssuedAt   int64               `json:"issuedAt"`
	ExpiresAt  int64               `json:"expiresAt"`
	Health     string              `json:"health,omitempty"`
	Fallback   string              `json:"fallback,omitempty"`
	Candidates []resolve.Candidate `json:"candidates"`
}

// Lookup converts the cached entry to the validated directory lookup shape.
func (e Entry) Lookup() resolve.Lookup {
	return resolve.Lookup{
		Service:    e.Service,
		Provider:   e.Provider,
		Endpoint:   e.Endpoint,
		Generation: e.Generation,
		IssuedAt:   e.IssuedAt,
		ExpiresAt:  e.ExpiresAt,
		Health:     e.Health,
		Fallback:   e.Fallback,
		Candidates: e.Candidates,
	}
}

func (e Entry) validate() error {
	if err := e.Lookup().Validate(e.Service); err != nil {
		return err
	}
	if e.Generation < 1 {
		return errors.New("cache entry generation must be at least 1")
	}
	return nil
}

func entryFromLookup(lookup resolve.Lookup) Entry {
	candidates := append([]resolve.Candidate{}, lookup.Candidates...)
	return Entry{
		Service:    lookup.Service,
		Provider:   lookup.Provider,
		Endpoint:   lookup.Endpoint,
		Generation: lookup.Generation,
		IssuedAt:   lookup.IssuedAt,
		ExpiresAt:  lookup.ExpiresAt,
		Health:     lookup.Health,
		Fallback:   lookup.Fallback,
		Candidates: candidates,
	}
}

type cacheDocument struct {
	Version   int              `json:"version"`
	UpdatedAt int64            `json:"updatedAt"`
	Services  map[string]Entry `json:"services"`
}

// CacheError reports a cache file read, validation or atomic persistence failure.
type CacheError struct {
	Reason string
}

func (e *CacheError) Error() string {
	return "cache error: " + e.Reason
}

// CacheView is a read-only view of the cache file with age/staleness metadata.
type CacheView struct {
	UpdatedAt time.Time
	Age       time.Duration
	Stale     bool
	Warnings  []string
	Services  []Entry
	now       time.Time
}

// Service returns a cached entry only while it has not passed its own expiry.
func (v CacheView) Service(name string) (Entry, bool) {
	for _, entry := range v.Services {
		if entry.Service != name {
			continue
		}
		if entry.ExpiresAt <= v.now.UnixMilli() {
			return Entry{}, false
		}
		return entry, true
	}
	return Entry{}, false
}

// ApplyResult reports whether a cache mutation was persisted and what changed.
type ApplyResult struct {
	Applied bool
	Changes []Entry
	Removed []string
	Ack     *Ack
}

// LoadCache reads and validates the cache file, serving unexpired entries with age warnings.
func LoadCache(path string, now time.Time, staleAfter time.Duration) (CacheView, error) {
	if strings.TrimSpace(path) == "" {
		return CacheView{}, &CacheError{Reason: "cache path must not be empty"}
	}
	if staleAfter < 0 {
		return CacheView{}, &CacheError{Reason: "stale threshold must not be negative"}
	}
	document, exists, err := readCacheDocument(path)
	if err != nil {
		return CacheView{}, err
	}
	if !exists {
		return CacheView{}, &CacheError{Reason: "cache file does not exist"}
	}
	return buildView(time.UnixMilli(document.UpdatedAt), document.Services, now, staleAfter), nil
}

type store struct {
	path    string
	now     func() time.Time
	writeMu sync.Mutex
	mu      sync.RWMutex
	entries map[string]Entry
	updated time.Time
}

func newStore(path string, now func() time.Time) (*store, error) {
	if strings.TrimSpace(path) == "" {
		return nil, &CacheError{Reason: "cache path must not be empty"}
	}
	if now == nil {
		now = time.Now
	}
	entries := map[string]Entry{}
	updated := time.Time{}
	document, exists, err := readCacheDocument(path)
	if err != nil {
		return nil, err
	}
	if exists {
		for name, entry := range document.Services {
			entries[name] = cloneEntry(entry)
		}
		updated = time.UnixMilli(document.UpdatedAt)
	}
	return &store{path: path, now: now, entries: entries, updated: updated}, nil
}

func (s *store) view(now time.Time, staleAfter time.Duration) CacheView {
	s.mu.RLock()
	entries := make(map[string]Entry, len(s.entries))
	for name, entry := range s.entries {
		entries[name] = cloneEntry(entry)
	}
	updated := s.updated
	s.mu.RUnlock()
	if updated.IsZero() {
		return CacheView{now: now, Services: []Entry{}}
	}
	return buildView(updated, entries, now, staleAfter)
}

func (s *store) since() map[string]int64 {
	s.mu.RLock()
	defer s.mu.RUnlock()
	since := make(map[string]int64, len(s.entries))
	for name, entry := range s.entries {
		if entry.Generation > 0 {
			since[name] = entry.Generation
		}
	}
	return since
}

func (s *store) applyEvent(event Event) (ApplyResult, error) {
	s.writeMu.Lock()
	defer s.writeMu.Unlock()
	next, result := s.nextForEvent(event)
	if !result.Applied {
		return ApplyResult{}, nil
	}
	if err := s.persist(next); err != nil {
		return ApplyResult{}, err
	}
	if event.HandoverID != "" {
		result.Ack = &Ack{
			Type:                cacheMessageType,
			HandoverID:          event.HandoverID,
			Service:             event.Service,
			ActiveSessionsOnOld: 0,
		}
	}
	return result, nil
}

func (s *store) nextForEvent(event Event) (map[string]Entry, ApplyResult) {
	s.mu.RLock()
	next := cloneEntries(s.entries)
	current, exists := s.entries[event.Service]
	s.mu.RUnlock()
	entry := entryFromLookup(event.lookup())
	switch event.Type {
	case EventEndpointChanged:
		if exists && event.Generation <= current.Generation {
			return nil, ApplyResult{}
		}
		next[event.Service] = entry
		return next, ApplyResult{Applied: true, Changes: []Entry{entry}}
	case EventCandidatesChanged:
		if exists && event.Generation < current.Generation {
			return nil, ApplyResult{}
		}
		if exists && event.Generation == current.Generation && sameEntry(current, entry) {
			return nil, ApplyResult{}
		}
		next[event.Service] = entry
		return next, ApplyResult{Applied: true, Changes: []Entry{entry}}
	case EventEndpointRetired:
		if !exists {
			return nil, ApplyResult{}
		}
		if event.Generation == current.Generation {
			delete(next, event.Service)
			return next, ApplyResult{Applied: true, Removed: []string{event.Service}}
		}
		if event.Generation < current.Generation &&
			current.Fallback != "" && current.Fallback == event.Endpoint {
			current.Fallback = ""
			next[event.Service] = current
			return next, ApplyResult{Applied: true, Changes: []Entry{current}}
		}
		return nil, ApplyResult{}
	default:
		return nil, ApplyResult{}
	}
}

func (s *store) applySnapshot(services []SnapshotService) (ApplyResult, error) {
	s.writeMu.Lock()
	defer s.writeMu.Unlock()
	s.mu.RLock()
	next := cloneEntries(s.entries)
	s.mu.RUnlock()
	var changes []Entry
	var removed []string
	for _, snapshot := range services {
		current, exists := next[snapshot.Service]
		if snapshot.Generation == 0 {
			if exists {
				delete(next, snapshot.Service)
				removed = append(removed, snapshot.Service)
			}
			continue
		}
		entry := entryFromLookup(snapshot.lookup())
		if exists {
			if snapshot.Generation < current.Generation {
				continue
			}
			if snapshot.Generation == current.Generation && sameEntry(current, entry) {
				continue
			}
		}
		next[snapshot.Service] = entry
		changes = append(changes, entry)
	}
	if len(changes) == 0 && len(removed) == 0 {
		return ApplyResult{}, nil
	}
	if err := s.persist(next); err != nil {
		return ApplyResult{}, err
	}
	return ApplyResult{Applied: true, Changes: changes, Removed: removed}, nil
}

func (s *store) applyLookup(lookup resolve.Lookup) (ApplyResult, error) {
	if err := lookup.Validate(lookup.Service); err != nil {
		return ApplyResult{}, &CacheError{Reason: "invalid lookup: " + err.Error()}
	}
	s.writeMu.Lock()
	defer s.writeMu.Unlock()
	s.mu.RLock()
	next := cloneEntries(s.entries)
	current, exists := s.entries[lookup.Service]
	s.mu.RUnlock()
	if lookup.Generation == 0 {
		if !exists {
			return ApplyResult{}, nil
		}
		delete(next, lookup.Service)
		if err := s.persist(next); err != nil {
			return ApplyResult{}, err
		}
		return ApplyResult{Applied: true, Removed: []string{lookup.Service}}, nil
	}
	entry := entryFromLookup(lookup)
	if exists {
		if lookup.Generation < current.Generation {
			return ApplyResult{}, nil
		}
		if lookup.Generation == current.Generation && sameEntry(current, entry) {
			return ApplyResult{}, nil
		}
	}
	next[lookup.Service] = entry
	if err := s.persist(next); err != nil {
		return ApplyResult{}, err
	}
	return ApplyResult{Applied: true, Changes: []Entry{entry}}, nil
}

// persist writes the new cache state atomically and fsyncs before committing memory.
func (s *store) persist(next map[string]Entry) error {
	updated := s.now()
	document := cacheDocument{
		Version:   cacheVersion,
		UpdatedAt: updated.UnixMilli(),
		Services:  next,
	}
	data, err := json.MarshalIndent(document, "", "  ")
	if err != nil {
		return &CacheError{Reason: "encode cache: " + err.Error()}
	}
	data = append(data, '\n')
	if err := writeCacheAtomic(s.path, data); err != nil {
		return err
	}
	s.mu.Lock()
	s.entries = next
	s.updated = updated
	s.mu.Unlock()
	return nil
}

func writeCacheAtomic(path string, data []byte) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, cacheDirMode); err != nil {
		return &CacheError{Reason: "create cache directory: " + err.Error()}
	}
	temp, err := os.CreateTemp(dir, ".phone-router-cache-*")
	if err != nil {
		return &CacheError{Reason: "create temp cache file: " + err.Error()}
	}
	tempPath := temp.Name()
	removeTemp := func() {
		_ = temp.Close()
		_ = os.Remove(tempPath)
	}
	if err := temp.Chmod(cacheFileMode); err != nil {
		removeTemp()
		return &CacheError{Reason: "chmod temp cache file: " + err.Error()}
	}
	if _, err := temp.Write(data); err != nil {
		removeTemp()
		return &CacheError{Reason: "write temp cache file: " + err.Error()}
	}
	if err := temp.Sync(); err != nil {
		removeTemp()
		return &CacheError{Reason: "fsync temp cache file: " + err.Error()}
	}
	if err := temp.Close(); err != nil {
		_ = os.Remove(tempPath)
		return &CacheError{Reason: "close temp cache file: " + err.Error()}
	}
	if err := os.Rename(tempPath, path); err != nil {
		_ = os.Remove(tempPath)
		return &CacheError{Reason: "rename cache file: " + err.Error()}
	}
	if err := syncDir(dir); err != nil {
		return err
	}
	return nil
}

func syncDir(dir string) error {
	handle, err := os.Open(dir)
	if err != nil {
		return &CacheError{Reason: "open cache directory for fsync: " + err.Error()}
	}
	defer handle.Close()
	if err := handle.Sync(); err != nil {
		return &CacheError{Reason: "fsync cache directory: " + err.Error()}
	}
	return nil
}

func readCacheDocument(path string) (cacheDocument, bool, error) {
	file, err := os.Open(path)
	if errors.Is(err, os.ErrNotExist) {
		return cacheDocument{}, false, nil
	}
	if err != nil {
		return cacheDocument{}, false, &CacheError{Reason: "open cache file: " + err.Error()}
	}
	defer file.Close()
	data, err := io.ReadAll(io.LimitReader(file, maxCacheBytes+1))
	if err != nil {
		return cacheDocument{}, false, &CacheError{Reason: "read cache file: " + err.Error()}
	}
	if len(data) > maxCacheBytes {
		return cacheDocument{}, false, &CacheError{Reason: "cache file exceeds size limit"}
	}
	trimmed := bytes.TrimSpace(data)
	if len(trimmed) == 0 || trimmed[0] != '{' {
		return cacheDocument{}, false, &CacheError{Reason: "cache file must be a JSON object"}
	}
	decoder := json.NewDecoder(bytes.NewReader(trimmed))
	decoder.DisallowUnknownFields()
	var document cacheDocument
	if err := decoder.Decode(&document); err != nil {
		return cacheDocument{}, false, &CacheError{Reason: "cache file is not valid cache JSON"}
	}
	var extra json.RawMessage
	if err := decoder.Decode(&extra); !errors.Is(err, io.EOF) {
		return cacheDocument{}, false, &CacheError{Reason: "cache file must contain one JSON object"}
	}
	if err := validateCacheDocument(document); err != nil {
		return cacheDocument{}, false, err
	}
	return document, true, nil
}

func validateCacheDocument(document cacheDocument) error {
	if document.Version != cacheVersion {
		return &CacheError{Reason: fmt.Sprintf("unsupported cache version %d", document.Version)}
	}
	if document.UpdatedAt <= 0 {
		return &CacheError{Reason: "cache updatedAt must be positive"}
	}
	if document.Services == nil {
		return &CacheError{Reason: "cache services must not be null"}
	}
	if len(document.Services) > maxCacheServices {
		return &CacheError{Reason: "cache contains too many services"}
	}
	for name, entry := range document.Services {
		if entry.Service != name {
			return &CacheError{Reason: "cache service key does not match entry service"}
		}
		if err := entry.validate(); err != nil {
			return &CacheError{Reason: "invalid cache entry: " + err.Error()}
		}
	}
	return nil
}

func buildView(updated time.Time, entries map[string]Entry, now time.Time, staleAfter time.Duration) CacheView {
	age := now.Sub(updated)
	if age < 0 {
		age = 0
	}
	names := make([]string, 0, len(entries))
	for name := range entries {
		names = append(names, name)
	}
	sort.Strings(names)
	services := make([]Entry, 0, len(names))
	warnings := make([]string, 0, len(names)+1)
	if staleAfter > 0 && age > staleAfter {
		warnings = append(
			warnings,
			fmt.Sprintf("cache is stale: updated %s ago (freshness window %s)", age.Round(time.Second), staleAfter))
	}
	for _, name := range names {
		entry := cloneEntry(entries[name])
		if entry.ExpiresAt <= now.UnixMilli() {
			warnings = append(warnings, fmt.Sprintf("cache entry %s has expired", name))
			continue
		}
		services = append(services, entry)
	}
	return CacheView{
		UpdatedAt: updated,
		Age:       age,
		Stale:     staleAfter > 0 && age > staleAfter,
		Warnings:  warnings,
		Services:  services,
		now:       now,
	}
}

func cloneEntry(entry Entry) Entry {
	entry.Candidates = append([]resolve.Candidate{}, entry.Candidates...)
	return entry
}

func cloneEntries(entries map[string]Entry) map[string]Entry {
	cloned := make(map[string]Entry, len(entries))
	for name, entry := range entries {
		cloned[name] = cloneEntry(entry)
	}
	return cloned
}

func sameEntry(first, second Entry) bool {
	return first.Service == second.Service &&
		first.Provider == second.Provider &&
		first.Endpoint == second.Endpoint &&
		first.Generation == second.Generation &&
		first.IssuedAt == second.IssuedAt &&
		first.ExpiresAt == second.ExpiresAt &&
		first.Health == second.Health &&
		first.Fallback == second.Fallback &&
		slices.Equal(first.Candidates, second.Candidates)
}
