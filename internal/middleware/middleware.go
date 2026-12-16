package middleware

import (
	"log"
	"net/http"
	"time"
)

// Logger logs HTTP requests.
func Logger(next http.Handler) http.Handler {
	return QuietLogger(next, nil)
}

// QuietLogger logs HTTP requests, except those quiet says to leave out once
// their status is known. It is for a request that arrives on a timer and has
// nothing to say when it worked: a synced peer calls twice a minute for as
// long as the pair exists, and a line each time would bury the rest of the log.
func QuietLogger(next http.Handler, quiet func(r *http.Request, status int) bool) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		wrapped := &responseWriter{ResponseWriter: w, statusCode: 200}
		next.ServeHTTP(wrapped, r)
		if quiet != nil && quiet(r, wrapped.statusCode) {
			return
		}
		log.Printf("%s %s %d %s", r.Method, r.URL.Path, wrapped.statusCode, time.Since(start))
	})
}

// CORS adds CORS headers for development.
func CORS(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
		w.Header().Set("Access-Control-Allow-Headers", "Content-Type")

		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}

		next.ServeHTTP(w, r)
	})
}

type responseWriter struct {
	http.ResponseWriter
	statusCode int
}

func (rw *responseWriter) WriteHeader(code int) {
	rw.statusCode = code
	rw.ResponseWriter.WriteHeader(code)
}
