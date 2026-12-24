package middleware

import "net/http"

// ResponseRecorder remembers the status code and the number of bytes written.
type ResponseRecorder struct {
	http.ResponseWriter
	StatusCode   int
	BytesWritten int
}

// NewResponseRecorder wraps w. The status is 200 until the handler sets another one.
func NewResponseRecorder(w http.ResponseWriter) *ResponseRecorder {
	return &ResponseRecorder{ResponseWriter: w, StatusCode: http.StatusOK}
}

func (r *ResponseRecorder) WriteHeader(code int) {
	r.StatusCode = code
	r.ResponseWriter.WriteHeader(code)
}

func (r *ResponseRecorder) Write(b []byte) (int, error) {
	n, err := r.ResponseWriter.Write(b)
	r.BytesWritten += n
	return n, err
}

// Unwrap lets http.ResponseController reach the original writer, so streamed responses are still flushed.
func (r *ResponseRecorder) Unwrap() http.ResponseWriter {
	return r.ResponseWriter
}
