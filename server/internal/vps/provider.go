package vps

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"time"

	"github.com/chinmay28/cobalt/server/internal/relay"
	"github.com/chinmay28/cobalt/server/internal/route"
	"github.com/chinmay28/cobalt/server/internal/stalker"
)

// Named is a portal to try, and what the person calls it.
type Named struct {
	Name   string
	Config stalker.Config
}

// channelsTried is how many channels are tried for a stream before a portal's
// streams are taken not to work: any one of them may be off the air.
const channelsTried = 4

// try logs in to a portal by d. With streams, it also has a channel's stream
// begin.
func try(ctx context.Context, d route.Dialer, p Named, streams bool) error {
	way := &route.Router{}
	way.Through(d)
	t := way.Transport()
	defer t.CloseIdleConnections()
	portal := stalker.New(p.Config, stalker.NewTransport(t))
	ctx, cancel := context.WithTimeout(ctx, 90*time.Second)
	defer cancel()
	if _, err := portal.Open(ctx); err != nil {
		return err
	}
	if !streams {
		return nil
	}
	channels, err := portal.Channels(ctx)
	if err != nil {
		return err
	}
	if len(channels) == 0 {
		return nil // Films alone, perhaps: the login is all there is to go by.
	}
	client := relay.NewClient(t)
	err = nil
	for i := 0; i < channelsTried && i < len(channels); i++ {
		// Spread over the list: a whole category can be off the air.
		c := channels[i*len(channels)/min(channelsTried, len(channels))]
		link, linkErr := portal.StreamURL(ctx, c)
		if linkErr != nil {
			err = linkErr
			continue
		}
		if err = begins(ctx, client, link); err == nil {
			return nil
		}
	}
	return err
}

func begins(ctx context.Context, client *http.Client, link stalker.Stream) error {
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, link.URL, nil)
	if err != nil {
		return err
	}
	for k, v := range link.Headers {
		req.Header.Set(k, v)
	}
	res, err := client.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode >= 400 {
		return fmt.Errorf("the stream server answered HTTP %d", res.StatusCode)
	}
	if _, err := io.ReadFull(res.Body, make([]byte, 1)); err != nil {
		return errors.New("the stream server sent nothing")
	}
	return nil
}

// errBlocked is a portal that works from home and not from the VPS.
type errBlocked struct {
	name  string
	cause error
}

func (e *errBlocked) Error() string {
	return e.name + ": " + stalker.RedactText(e.cause.Error())
}

// errPortal is a portal that works neither from the VPS nor from home.
type errPortal struct{ *errBlocked }

// tryAll finds out whether the portals work by d. It fails with *errBlocked
// for one that works from home and not by d. A portal that does not work from
// home either is no fault of the VPS's, and is passed over so long as another
// works; when none does it fails with errPortal.
// home is how they are reached otherwise; nil when that may not be asked, as
// it may not once nothing is to go straight there.
func tryAll(ctx context.Context, d, home route.Dialer, portals []Named, note func(string)) error {
	worked := 0
	var first error
	for _, p := range portals {
		note("Trying " + p.Name + " from the VPS")
		err := try(ctx, d, p, true)
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if err == nil {
			worked++
			continue
		}
		if home != nil {
			note("Trying " + p.Name + " from home, to compare")
			if try(ctx, home, p, true) == nil {
				return &errBlocked{name: p.Name, cause: err}
			}
		}
		if first == nil {
			first = &errBlocked{name: p.Name, cause: err}
			if home != nil {
				first = errPortal{&errBlocked{name: p.Name, cause: err}}
			}
		}
	}
	if worked == 0 && first != nil {
		return first
	}
	return nil
}
