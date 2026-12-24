package middleware

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/alicebob/miniredis/v2"
	"github.com/redis/go-redis/v9"
)

func TestRateLimitMiddleware(t *testing.T) {
	s, err := miniredis.Run()
	if err != nil {
		t.Fatalf("failed to start miniredis: %v", err)
	}
	defer s.Close()

	rdb := redis.NewClient(&redis.Options{
		Addr: s.Addr(),
	})

	nextHandler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
		w.Write([]byte("OK"))
	})

	handler := RateLimitMiddleware(rdb, 2)(nextHandler)

	tests := []struct {
		name           string
		path           string
		clientID       string
		expectedStatus int
	}{
		{
			name:           "Health Check Bypass 1",
			path:           "/health",
			clientID:       "client1",
			expectedStatus: http.StatusOK,
		},
		{
			name:           "Health Check Bypass 2",
			path:           "/health",
			clientID:       "client1",
			expectedStatus: http.StatusOK, // shouldn't consume quota
		},
		{
			name:           "API Request 1 (Success)",
			path:           "/api",
			clientID:       "client1",
			expectedStatus: http.StatusOK,
		},
		{
			name:           "API Request 2 (Success)",
			path:           "/api",
			clientID:       "client1",
			expectedStatus: http.StatusOK,
		},
		{
			name:           "API Request 3 (Rate Limited)",
			path:           "/api",
			clientID:       "client1",
			expectedStatus: http.StatusTooManyRequests,
		},
		{
			name:           "Another Client (Success)",
			path:           "/api",
			clientID:       "client2",
			expectedStatus: http.StatusOK,
		},
	}

	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			req := httptest.NewRequest("GET", tc.path, nil)
			c, req := withClient(req)
			c.id = tc.clientID

			rr := httptest.NewRecorder()
			handler.ServeHTTP(rr, req)

			if status := rr.Code; status != tc.expectedStatus {
				t.Errorf("handler returned wrong status code for %s: got %v want %v",
					tc.name, status, tc.expectedStatus)
			}
		})
	}
}

// newLimitedClient returns the fake Redis server and a function that sends one request as "client1".
func newLimitedClient(t *testing.T, limit int) (*miniredis.Miniredis, func() *httptest.ResponseRecorder) {
	t.Helper()
	server := miniredis.RunT(t)
	rdb := redis.NewClient(&redis.Options{Addr: server.Addr()})
	t.Cleanup(func() { rdb.Close() })

	handler := RateLimitMiddleware(rdb, limit)(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusOK)
	}))

	return server, func() *httptest.ResponseRecorder {
		c, req := withClient(httptest.NewRequest("GET", "/api", nil))
		c.id = "client1"
		rr := httptest.NewRecorder()
		handler.ServeHTTP(rr, req)
		return rr
	}
}

func TestRateLimitWindowEnds(t *testing.T) {
	server, send := newLimitedClient(t, 1)

	if code := send().Code; code != http.StatusOK {
		t.Fatalf("first request: got %d, want 200", code)
	}
	server.FastForward(20 * time.Second)

	rejected := send()
	if rejected.Code != http.StatusTooManyRequests {
		t.Fatalf("second request: got %d, want 429", rejected.Code)
	}
	if got := rejected.Header().Get("Retry-After"); got != "40" {
		t.Errorf("Retry-After: got %q, want the 40 seconds left in the window", got)
	}

	server.FastForward(41 * time.Second)
	if code := send().Code; code != http.StatusOK {
		t.Errorf("after the window: got %d, want 200", code)
	}
}

func TestRateLimitRepairsCounterWithoutExpiry(t *testing.T) {
	server, send := newLimitedClient(t, 1)
	server.Set("ratelimit:client1", "500") // left behind without an expiry

	if code := send().Code; code != http.StatusTooManyRequests {
		t.Fatalf("got %d, want 429", code)
	}
	server.FastForward(61 * time.Second)
	if code := send().Code; code != http.StatusOK {
		t.Errorf("the client stays blocked: got %d, want 200", code)
	}
}

func TestRateLimitAllowsRequestsWhenRedisIsDown(t *testing.T) {
	server, send := newLimitedClient(t, 1)
	server.Close()

	for i := 0; i < 3; i++ {
		if code := send().Code; code != http.StatusOK {
			t.Fatalf("request %d: got %d, want 200", i+1, code)
		}
	}
}
