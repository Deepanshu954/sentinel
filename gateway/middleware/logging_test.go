package middleware

import (
	"bytes"
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/golang-jwt/jwt/v5"
)

func TestLogLineNamesTheAuthenticatedClient(t *testing.T) {
	var output bytes.Buffer
	previous := slog.Default()
	slog.SetDefault(slog.New(slog.NewJSONHandler(&output, nil)))
	defer slog.SetDefault(previous)

	secret := []byte("test-secret")
	token, err := jwt.NewWithClaims(jwt.SigningMethodHS256, jwt.MapClaims{
		"client_id": "client123",
		"exp":       time.Now().Add(time.Hour).Unix(),
	}).SignedString(secret)
	if err != nil {
		t.Fatal(err)
	}

	teapot := http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusTeapot)
		w.Write([]byte("short and stout"))
	})
	req := httptest.NewRequest("GET", "/api/tea", nil)
	req.Header.Set("Authorization", "Bearer "+token)
	LoggingMiddleware(AuthMiddleware(secret)(teapot)).ServeHTTP(httptest.NewRecorder(), req)

	var line struct {
		ClientID string `json:"client_id"`
		Status   int    `json:"status"`
		Bytes    int    `json:"bytes"`
	}
	if err := json.Unmarshal(output.Bytes(), &line); err != nil {
		t.Fatalf("cannot read log line %q: %v", output.String(), err)
	}
	if line.ClientID != "client123" || line.Status != http.StatusTeapot || line.Bytes != 15 {
		t.Errorf("unexpected log line: %+v", line)
	}
}

func TestNormalizeRoute(t *testing.T) {
	for path, want := range map[string]string{
		"/health":           "/health",
		"/metrics":          "/metrics",
		"/api/products/123": "/api/*",
		"/wp-login.php":     "/other",
	} {
		if got := normalizeRoute(path); got != want {
			t.Errorf("normalizeRoute(%q) = %q, want %q", path, got, want)
		}
	}
}
