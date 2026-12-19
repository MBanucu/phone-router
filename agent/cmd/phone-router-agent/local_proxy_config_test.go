package main

import (
	"context"
	"testing"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/resolve"
)

func TestLocalProxyConfigUsesResolverSuffixWhenFlagEmpty(t *testing.T) {
	cfg := config.Config{
		Services: []config.Service{{Name: "demo.dir"}},
		Resolver: &config.ResolverConfig{Suffix: "dir"},
	}
	built := localProxyConfig(cfg, "127.0.0.1:0", "", fakeServiceResolver{}, nil, nil)
	if built.Suffix != ".dir" {
		t.Fatalf("Suffix = %q, want .dir derived from resolver.suffix", built.Suffix)
	}
	if !built.Services["demo.dir"] {
		t.Fatalf("Services = %v, want demo.dir preserved", built.Services)
	}
}

type fakeServiceResolver struct{}

func (fakeServiceResolver) LookupContext(context.Context, string) (resolve.Lookup, error) {
	return resolve.Lookup{}, nil
}
