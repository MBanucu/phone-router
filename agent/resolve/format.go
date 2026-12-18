package resolve

import (
	"encoding/json"
	"fmt"
	"strings"
	"time"
)

const expiredCountdown = "expired"

// FormatText renders the lookup with an expiry countdown and candidates in
// the exact rank order returned by the directory.
func (l Lookup) FormatText(now time.Time) string {
	lines := []string{
		fmt.Sprintf("service: %s", l.Service),
		fmt.Sprintf("endpoint: %s", l.Endpoint),
		fmt.Sprintf("provider: %s", l.Provider),
		fmt.Sprintf("health: %s", l.Health),
		fmt.Sprintf("generation: %d", l.Generation),
		fmt.Sprintf("expires in: %s", countdown(l.ExpiresAt, now)),
	}
	if l.Fallback != "" {
		lines = append(lines, fmt.Sprintf("fallback: %s", l.Fallback))
	}
	if len(l.Candidates) == 0 {
		lines = append(lines, "candidates: none")
	} else {
		lines = append(lines, "candidates:")
		for index, candidate := range l.Candidates {
			lines = append(lines, fmt.Sprintf("  %d. %s %s (expires in %s)",
				index+1, candidate.Kind, candidate.Address, countdown(candidate.ExpiresAt, now)))
		}
	}
	return strings.Join(lines, "\n") + "\n"
}

// FormatJSON renders the validated lookup document with candidates in the
// exact rank order returned by the directory.
func (l Lookup) FormatJSON() ([]byte, error) {
	rendered, err := json.MarshalIndent(l, "", "  ")
	if err != nil {
		return nil, fmt.Errorf("render resolve JSON: %w", err)
	}
	return append(rendered, '\n'), nil
}

func countdown(expiresAt int64, now time.Time) string {
	remaining := time.Duration(expiresAt-now.UnixMilli()) * time.Millisecond
	if remaining <= 0 {
		return expiredCountdown
	}
	return remaining.Truncate(time.Second).String()
}
