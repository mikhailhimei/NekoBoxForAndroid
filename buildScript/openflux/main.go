// SPDX-License-Identifier: GPL-3.0-or-later
package main

import (
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"syscall"
	"time"

	"github.com/p1neappleXpress/OpenFlux/share"
	mobile "openflux-mobile"
)

type proxyConfig struct {
	Link        string
	Listen      string
	Username    string
	Password    string
	CookieStore string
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
	if config.CookieStore != "" {
		if err := mobile.SetCookieStorePath(config.CookieStore); err != "" {
			return fmt.Errorf("could not initialize OpenFlux cookie storage")
		}
	}
	stopCaptcha := make(chan struct{})
	defer close(stopCaptcha)
	solved := make(chan struct{}, 1)
	go relayCaptcha(os.Args[1], stopCaptcha, solved)
	singleVolga := !profile.Negotiate && profile.Mode == "" && profile.Transports[0].Type == "vyandex"
	errorMessage := startProxy(profile, config)
	if errorMessage != "" && singleVolga && mobile.PendingCaptchaReason() == "smartcaptcha" {
		select {
		case <-solved:
			errorMessage = startProxy(profile, config)
		case <-time.After(3 * time.Minute):
			return fmt.Errorf("Yandex verification timed out")
		}
	}
	if errorMessage != "" {
		if singleVolga && mobile.PendingCaptchaReason() == "smartcaptcha" {
			return fmt.Errorf("Yandex still requires verification")
		}
		logs := mobile.ReadLogs()
		if strings.Contains(errorMessage, "handshake timed out") {
			for _, line := range strings.Split(logs, "\n") {
				const diagnostic = "[SESSION] handshake not complete (handshake-failure): "
				if _, detail, ok := strings.Cut(line, diagnostic); ok {
					return fmt.Errorf("OpenFlux handshake timed out: %s", detail)
				}
			}
			return fmt.Errorf("OpenFlux handshake timed out")
		}
		return fmt.Errorf("OpenFlux transport failed to start")
	}
	defer mobile.StopProxy()
	if singleVolga && mobile.ProxyIsConnected() {
		path := os.Args[1] + ".document"
		_ = os.WriteFile(path, nil, 0600)
		defer os.Remove(path)
	}
	signals := make(chan os.Signal, 1)
	signal.Notify(signals, syscall.SIGINT, syscall.SIGTERM)
	defer signal.Stop(signals)
	<-signals
	return nil
}

// relayCaptcha connects the mobile core's manual check callbacks to the NekoBox UI.
func relayCaptcha(profilePath string, stop <-chan struct{}, solved chan<- struct{}) {
	request := profilePath + ".captcha"
	answer := request + ".answer"
	defer os.Remove(request)
	defer os.Remove(answer)
	tick := time.NewTicker(500 * time.Millisecond)
	defer tick.Stop()
	var last string
	for {
		select {
		case <-stop:
			return
		case <-tick.C:
		}
		url := mobile.PendingCaptchaURL()
		proxy := mobile.PendingCaptchaProxy()
		if url == "" || mobile.PendingCaptchaOwn() || mobile.PendingCaptchaReason() != "smartcaptcha" {
			_ = os.Remove(request)
			_ = os.Remove(answer)
			last = ""
			continue
		}
		identity := url + "\n" + proxy
		if identity != last {
			payload, _ := json.Marshal(map[string]string{"url": url, "proxy": proxy,
				"id": strconv.FormatInt(time.Now().UnixNano(), 10)})
			_ = os.Remove(answer)
			temp := request + ".tmp"
			if err := os.WriteFile(temp, payload, 0600); err != nil {
				continue
			}
			if err := os.Rename(temp, request); err != nil {
				continue
			}
			last = identity
		}
		data, err := os.ReadFile(answer)
		if err == nil {
			_ = os.Remove(answer)
			if len(data) <= 8192 && strings.HasPrefix(string(data), "spravka=") {
				if mobile.SubmitCaptchaCookies(string(data)) == "" {
					select {
					case solved <- struct{}{}:
					default:
					}
				}
				_ = os.Remove(request)
				last = ""
			}
		}
	}
}

func main() {
	if err := run(); err != nil {
		if len(os.Args) == 2 && os.Args[1] != "inspect" {
			_ = os.WriteFile(os.Args[1]+".error", []byte(err.Error()), 0600)
		}
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
