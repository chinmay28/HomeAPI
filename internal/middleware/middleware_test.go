package middleware

import (
	"bytes"
	"log"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestQuietLogger(t *testing.T) {
	next := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("fail") != "" {
			w.WriteHeader(http.StatusBadGateway)
		}
	})
	quiet := func(r *http.Request, status int) bool { return r.URL.Path == "/timer" && status == http.StatusOK }

	tests := []struct {
		name    string
		handler http.Handler
		url     string
		logged  bool
	}{
		{"Logger logs everything", Logger(next), "/timer", true},
		{"an ordinary request is logged", QuietLogger(next, quiet), "/api/entries", true},
		{"the quiet request is not, when it worked", QuietLogger(next, quiet), "/timer", false},
		{"the quiet request is, when it failed", QuietLogger(next, quiet), "/timer?fail=1", true},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			var buf bytes.Buffer
			was := log.Writer()
			log.SetOutput(&buf)
			defer log.SetOutput(was)
			tt.handler.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest("POST", tt.url, nil))
			if got := strings.Contains(buf.String(), "POST /"); got != tt.logged {
				t.Errorf("logged = %v (%q), want %v", got, buf.String(), tt.logged)
			}
		})
	}
}
