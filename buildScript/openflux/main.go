// SPDX-License-Identifier: GPL-3.0-or-later
package main

import (
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/signal"
	"strings"
	"syscall"

	"github.com/p1neappleXpress/OpenFlux/share"
	mobile "openflux-mobile"
)

type proxyConfig struct {
	Link     string
	Listen   string
	Username string
	Password string
}

type sessionTransport struct {
	Name     string            `json:"name"`
	Type     string            `json:"type"`
	URL      string            `json:"url"`
	Priority int               `json:"priority,omitempty"`
	Params   map[string]string `json:"params,omitempty"`
}

func startProxy(profile share.Config, config proxyConfig) string {
	first := profile.Transports[0]
	if profile.Mode == share.ModeStream {
		return mobile.StartStreamProxy(first.Type, first.URL, config.Listen, config.Username, config.Password, "")
	}
	if !profile.Negotiate {
		return mobile.StartProxy(first.Type, first.URL, profile.Secret, profile.Codec, "", "",
			config.Listen, config.Username, config.Password, "")
	}
	transports := make([]sessionTransport, 0, len(profile.Transports))
	counts := make(map[string]int)
	for _, source := range profile.Transports {
		counts[source.Type]++
		name := source.Name
		if name == "" {
			name = source.Type
			if n := counts[source.Type]; n > 1 {
				name = fmt.Sprintf("%s-%d", name, n)
			}
		}
		target := sessionTransport{Name: name, Type: source.Type, URL: source.URL, Priority: source.Priority}
		if source.Type == "direct" {
			target.Params = map[string]string{"dial": source.Dial}
		}
		transports = append(transports, target)
	}
	specs, err := json.Marshal(struct {
		Context    string             `json:"context"`
		Transports []sessionTransport `json:"transports"`
	}{profile.Context, transports})
	if err != nil {
		return "could not encode session configuration"
	}
	return mobile.StartSessionProxy(string(specs), profile.Secret, config.Listen, config.Username, config.Password, "")
}

func run() error {
	if len(os.Args) != 2 {
		return fmt.Errorf("expected an operation")
	}
	if os.Args[1] == "inspect" {
		link, err := io.ReadAll(io.LimitReader(os.Stdin, 32769))
		if err != nil || len(link) > 32768 {
			return fmt.Errorf("could not read OpenFlux link")
		}
		profile, err := share.Decode(strings.TrimSpace(string(link)))
		if err != nil {
			return fmt.Errorf("invalid OpenFlux link")
		}
		return json.NewEncoder(os.Stdout).Encode(struct {
			Name string `json:"name"`
		}{profile.Name})
	}

	data, err := os.ReadFile(os.Args[1])
	if err != nil {
		return fmt.Errorf("could not read OpenFlux profile")
	}
	var config proxyConfig
	if err := json.Unmarshal(data, &config); err != nil ||
		!strings.HasPrefix(config.Listen, "127.0.0.1:") || config.Username == "" || config.Password == "" {
		return fmt.Errorf("invalid local OpenFlux configuration")
	}
	profile, err := share.Decode(config.Link)
	if err != nil {
		return fmt.Errorf("invalid OpenFlux link")
	}
	mobile.SetDebugLevel(0)
	mobile.SetLowMemory(true)
	if errorMessage := startProxy(profile, config); errorMessage != "" {
		return fmt.Errorf("OpenFlux transport failed to start")
	}
	defer mobile.StopProxy()
	signals := make(chan os.Signal, 1)
	signal.Notify(signals, syscall.SIGINT, syscall.SIGTERM)
	defer signal.Stop(signals)
	<-signals
	return nil
}

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
