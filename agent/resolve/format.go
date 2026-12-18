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

// FormatProbeText renders the lookup followed by the chosen candidate and the
// probe results in attempted rank order.
func (l Lookup) FormatProbeText(report ProbeReport, now time.Time) string {
	var builder strings.Builder
	builder.WriteString(l.FormatText(now))
	if report.Chosen == nil {
		builder.WriteString("chosen: none\n")
	} else {
		fmt.Fprintf(&builder, "chosen: %s %s\n", report.Chosen.Kind, report.Chosen.Address)
	}
	if len(report.Probes) == 0 {
		builder.WriteString("probes: none\n")
		return builder.String()
	}
	builder.WriteString("probes:\n")
	for index, result := range report.Probes {
		fmt.Fprintf(&builder, "  %d. %s %s %s (%dms)", index+1, result.Outcome,
			result.Kind, result.Address, result.DurationMillis)
		if result.Detail != "" {
			fmt.Fprintf(&builder, ": %s", result.Detail)
		}
		builder.WriteByte('\n')
	}
	return builder.String()
}

type probeDocument struct {
	Lookup
	Chosen *Candidate    `json:"chosen"`
	Probes []ProbeResult `json:"probes"`
}

// FormatProbeJSON renders the lookup fields plus chosen candidate and probe
// results as one JSON document.
func (l Lookup) FormatProbeJSON(report ProbeReport) ([]byte, error) {
	if report.Probes == nil {
		report.Probes = []ProbeResult{}
	}
	document := probeDocument{Lookup: l, Chosen: report.Chosen, Probes: report.Probes}
	rendered, err := json.MarshalIndent(document, "", "  ")
	if err != nil {
		return nil, fmt.Errorf("render resolve probe JSON: %w", err)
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
