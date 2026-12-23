package main

import "C"
import (
	"context"
	"encoding/json"
	"github.com/openai/tunnel-client/pkg/runtimeapp"
	"github.com/openai/tunnel-client/pkg/runtimeconfig"
	"go.uber.org/fx"
	"io"
	"runtime/cgo"
	"time"
)

type session struct {
	stop context.CancelFunc
	done chan struct{}
}

//export controlStart
func controlStart(input *C.char) C.size_t {
	var data struct {
		Args []string
		Env  map[string]string
	}
	if json.Unmarshal([]byte(C.GoString(input)), &data) != nil {
		return 0
	}
	cfg, err := runtimeconfig.Load(data.Args, runtimeconfig.FlavorRuntime, func(k string) (string, bool) { v, ok := data.Env[k]; return v, ok })
	if err != nil {
		return 0
	}
	app := runtimeapp.New(cfg, fx.Provide(func() io.Writer { return io.Discard }), fx.NopLogger)
	if app.Err() != nil {
		return 0
	}
	ctx, cancel := context.WithCancel(context.Background())
	s := &session{cancel, make(chan struct{})}
	go func() {
		defer close(s.done)
		if app.Start(ctx) != nil {
			return
		}
		select {
		case <-ctx.Done():
		case <-app.Done():
		}
		end, finish := context.WithTimeout(context.Background(), 5*time.Second)
		defer finish()
		app.Stop(end)
	}()
	return C.size_t(cgo.NewHandle(s))
}

//export controlDone
func controlDone(id C.size_t) C.int {
	select {
	case <-cgo.Handle(id).Value().(*session).done:
		return 1
	default:
		return 0
	}
}

//export controlStop
func controlStop(id C.size_t) {
	h := cgo.Handle(id)
	s := h.Value().(*session)
	s.stop()
	<-s.done
	h.Delete()
}
func main() {}
