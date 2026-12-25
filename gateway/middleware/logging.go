package middleware

import (
	"log/slog"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/Deepanshu954/sentinel/gateway/metrics"
)

// LoggingMiddleware writes one structured log line per request and records its Prometheus metrics.
func LoggingMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		recorder := NewResponseRecorder(w)
		_, r = withClient(r)

		next.ServeHTTP(recorder, r)

		latency := time.Since(start)
		route := normalizeRoute(r.URL.Path)
		metrics.RequestsTotal.WithLabelValues(r.Method, route, strconv.Itoa(recorder.StatusCode)).Inc()
		metrics.LatencySeconds.WithLabelValues(r.Method, route).Observe(latency.Seconds())

		slog.Info("request completed",
			"method", r.Method,
			"path", r.URL.Path,
			"status", recorder.StatusCode,
			"latency_ms", latency.Milliseconds(),
			"client_id", ClientIDFromContext(r.Context()),
			"bytes", recorder.BytesWritten,
		)
	})
}

// normalizeRoute turns paths into a few fixed labels. With raw paths such as /api/products/123,
// Prometheus would store a separate time series for every product.
func normalizeRoute(path string) string {
	switch {
	case isPublic(path):
		return path
	case strings.HasPrefix(path, "/api/"):
		return "/api/*"
	default:
		return "/other"
	}
}
