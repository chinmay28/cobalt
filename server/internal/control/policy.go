package control

import (
	"strings"

	"github.com/chinmay28/cobalt/server/internal/stalker"
)

// SectionLive is the section a rule names for live TV; the library's are the
// portal's own ("vod", "series", …).
const SectionLive = "live"

// Category is one a policy lets through, with its name as it was when chosen,
// for whoever reads the policy on a client that has not that portal.
type Category struct {
	ID    string `json:"id"`
	Title string `json:"title,omitempty"`
}

// Rule narrows one section of one portal to the categories it names.
type Rule struct {
	// Portal is the portal's key: see PortalKey.
	Portal string `json:"portal"`
	// PortalName is what the client that wrote the rule calls the portal.
	PortalName string `json:"portalName,omitempty"`
	Section    string `json:"section"`
	// Categories are all that is listed of the section; none lists nothing.
	Categories []Category `json:"categories"`
}

// Policy is a set of rules with a name, to be given to clients.
//
// The contract: a section of a portal that a policy has a rule for lists the
// rule's categories and searches within them, and nothing else of it; one it
// has no rule for is as the portal has it. A policy says nothing of what may
// be played: only of what is listed and what a search finds.
type Policy struct {
	ID    string `json:"id"`
	Name  string `json:"name"`
	Rules []Rule `json:"rules"`
}

// PortalKey is what a rule knows a portal by: its address without the scheme,
// in lower case, the same however it was typed and whichever MAC is used
// there. Empty for what is no address.
func PortalKey(address string) string {
	base, ok := stalker.NormalizeURL(address)
	if !ok {
		return ""
	}
	if i := strings.Index(base, "://"); i >= 0 {
		base = base[i+3:]
	}
	return strings.ToLower(base)
}

// Scope is what a policy leaves of one section of one portal.
type Scope struct {
	// Narrowed says there is a rule: only what Has is listed.
	Narrowed bool
	ids      map[string]bool
	order    []string
}

// Scope is what p leaves of section at the portal with key portal. A nil
// policy narrows nothing.
func (p *Policy) Scope(portal, section string) Scope {
	if p == nil {
		return Scope{}
	}
	for _, r := range p.Rules {
		if r.Portal != portal || r.Section != section {
			continue
		}
		s := Scope{Narrowed: true, ids: map[string]bool{}}
		for _, c := range r.Categories {
			if !s.ids[c.ID] {
				s.ids[c.ID] = true
				s.order = append(s.order, c.ID)
			}
		}
		return s
	}
	return Scope{}
}

// Has reports whether the category with this id is listed. The category that
// holds everything is not one of a narrowed section's.
func (s Scope) Has(id string) bool { return !s.Narrowed || s.ids[id] }

// IDs is the categories of a narrowed section, in the rule's order.
func (s Scope) IDs() []string { return s.order }

// clean tidies a policy as it was sent: names trimmed, rules with no portal
// or section dropped, a second rule for the same section dropped, and nothing
// longer than it has any business being. False for one with no name.
func (p Policy) clean() (Policy, bool) {
	out := Policy{ID: p.ID, Name: cut(strings.TrimSpace(p.Name), 80), Rules: []Rule{}}
	if out.Name == "" {
		return out, false
	}
	seen := map[string]bool{}
	for _, r := range p.Rules {
		key := r.Portal + "\x00" + r.Section
		if r.Portal == "" || r.Section == "" || seen[key] || len(out.Rules) >= maxRules {
			continue
		}
		seen[key] = true
		rule := Rule{Portal: cut(r.Portal, 300), PortalName: cut(r.PortalName, 80), Section: cut(r.Section, 40), Categories: []Category{}}
		had := map[string]bool{}
		for _, c := range r.Categories {
			if c.ID == "" || had[c.ID] || len(rule.Categories) >= maxCategories {
				continue
			}
			had[c.ID] = true
			rule.Categories = append(rule.Categories, Category{ID: cut(c.ID, 100), Title: cut(c.Title, 120)})
		}
		out.Rules = append(out.Rules, rule)
	}
	return out, true
}

const (
	maxRules      = 200
	maxCategories = 2000
	maxPolicies   = 100
	maxClients    = 200
)

func cut(s string, most int) string {
	if len(s) <= most {
		return s
	}
	s = s[:most]
	// Not through the middle of a letter.
	for len(s) > 0 && s[len(s)-1]&0xC0 == 0x80 {
		s = s[:len(s)-1]
	}
	if len(s) > 0 && s[len(s)-1]&0xC0 == 0xC0 {
		s = s[:len(s)-1]
	}
	return s
}
