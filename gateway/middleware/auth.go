package middleware

import (
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"strings"

	"github.com/golang-jwt/jwt/v5"
)

// AuthMiddleware checks the JWT bearer token and stores its client_id for the other middleware.
// secret must not be empty: an empty key would accept tokens that anybody can sign.
func AuthMiddleware(secret []byte) func(http.Handler) http.Handler {
	parser := jwt.NewParser(jwt.WithValidMethods([]string{jwt.SigningMethodHS256.Alg()}))
	key := func(*jwt.Token) (any, error) { return secret, nil }

	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if isPublic(r.URL.Path) {
				next.ServeHTTP(w, r)
				return
			}

			header := r.Header.Get("Authorization")
			if header == "" {
				writeAuthError(w, "missing_header")
				return
			}

			scheme, tokenString, found := strings.Cut(header, " ")
			if !found || !strings.EqualFold(scheme, "Bearer") {
				writeAuthError(w, "invalid_format")
				return
			}

			claims := jwt.MapClaims{}
			if _, err := parser.ParseWithClaims(tokenString, claims, key); err != nil {
				reason := "invalid_token"
				if errors.Is(err, jwt.ErrTokenExpired) {
					reason = "expired_token"
				}
				slog.Warn("jwt validation failed", "error", err, "reason", reason)
				writeAuthError(w, reason)
				return
			}

			clientID, _ := claims["client_id"].(string)
			if clientID == "" {
				clientID = "unknown"
			}

			c, r := withClient(r)
			c.id = clientID
			next.ServeHTTP(w, r)
		})
	}
}

// isPublic reports whether a path needs no token and no rate limit.
func isPublic(path string) bool {
	return path == "/health" || path == "/metrics"
}

func writeAuthError(w http.ResponseWriter, reason string) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusUnauthorized)
	json.NewEncoder(w).Encode(map[string]string{
		"error":  "unauthorized",
		"reason": reason,
	})
}
