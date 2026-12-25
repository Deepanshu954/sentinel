package middleware

import (
	"context"
	"encoding/json"
	"log/slog"
	"net/http"
	"strconv"
	"time"

	"github.com/redis/go-redis/v9"

	"github.com/Deepanshu954/sentinel/gateway/metrics"
)

const rateLimitWindow = time.Minute

// countRequest adds one to the counter and gives it an expiry in the same step. As two separate
// commands, a crash in between would leave a counter that never expires and blocks the client for good.
var countRequest = redis.NewScript(`
local count = redis.call('INCR', KEYS[1])
local ttl = redis.call('PTTL', KEYS[1])
if ttl < 0 then
  ttl = tonumber(ARGV[1])
  redis.call('PEXPIRE', KEYS[1], ttl)
end
return {count, ttl}
`)

// RateLimitMiddleware allows each client limit requests per minute (fixed window, counted in Redis).
// If Redis is down, requests pass: losing the limit is better than losing the API.
func RateLimitMiddleware(rdb *redis.Client, limit int) func(http.Handler) http.Handler {
	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if isPublic(r.URL.Path) {
				next.ServeHTTP(w, r)
				return
			}

			clientID := ClientIDFromContext(r.Context())
			count, resetIn, err := countInWindow(r.Context(), rdb, clientID)
			if err != nil {
				slog.Warn("rate limit check failed, allowing request", "client_id", clientID, "error", err)
				next.ServeHTTP(w, r)
				return
			}

			if count > int64(limit) {
				metrics.RateLimitedTotal.WithLabelValues(clientID).Inc()
				slog.Warn("rate limit exceeded", "client_id", clientID, "limit", limit)
				writeRateLimitError(w, resetIn)
				return
			}

			next.ServeHTTP(w, r)
		})
	}
}

// countInWindow counts this request and returns the count so far and the time until the window ends.
func countInWindow(ctx context.Context, rdb *redis.Client, clientID string) (int64, time.Duration, error) {
	keys := []string{"ratelimit:" + clientID}
	result, err := countRequest.Run(ctx, rdb, keys, rateLimitWindow.Milliseconds()).Int64Slice()
	if err != nil {
		return 0, 0, err
	}
	return result[0], time.Duration(result[1]) * time.Millisecond, nil
}

func writeRateLimitError(w http.ResponseWriter, resetIn time.Duration) {
	// Round up, so a client that waits exactly this long is not rejected again.
	retryAfter := int((resetIn + time.Second - 1) / time.Second)

	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Retry-After", strconv.Itoa(retryAfter))
	w.WriteHeader(http.StatusTooManyRequests)
	json.NewEncoder(w).Encode(map[string]any{
		"error":       "rate_limit_exceeded",
		"retry_after": retryAfter,
	})
}
