package middleware

import (
	"context"
	"net/http"
)

type contextKey string

const clientKey contextKey = "client"

const anonymousClient = "anonymous"

// client is shared by the whole middleware chain. Logging runs before authentication, so it
// puts an empty client into the context and reads the ID after the request is done.
type client struct {
	id string
}

// ClientIDFromContext returns the ID that AuthMiddleware found in the token.
func ClientIDFromContext(ctx context.Context) string {
	if c, ok := ctx.Value(clientKey).(*client); ok && c.id != "" {
		return c.id
	}
	return anonymousClient
}

// withClient returns the request's client, adding one to the context if there is none.
func withClient(r *http.Request) (*client, *http.Request) {
	if c, ok := r.Context().Value(clientKey).(*client); ok {
		return c, r
	}
	c := &client{}
	return c, r.WithContext(context.WithValue(r.Context(), clientKey, c))
}
