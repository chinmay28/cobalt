package transfers

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sync"
)

// Store is where the list of jobs is kept between one run of the server and
// the next.
type Store interface {
	// Load gives the jobs as last saved; none if nothing was. It fails if
	// what was saved cannot be read, and the manager then starts with none:
	// the uploads it knew of are lost, which is better than a server that
	// will not start.
	Load() ([]Job, error)
	// Save replaces what is kept.
	Save([]Job) error
}

// FileStore keeps the jobs as JSON in the file at path. A save writes beside
// the file and renames over it, so a process killed half-way leaves the old
// list, not half of a new one. The file says what was saved and from where,
// so it is the owner's alone to read (0600).
//
// A file that will not read is moved aside (path + ".unreadable") and
// reported by Load, so that what is saved next does not write over it.
//
// It is safe for use by many goroutines at once.
func FileStore(path string) Store { return &fileStore{path: path} }

type fileStore struct {
	path string
	mu   sync.Mutex
}

// kept is a job as the file holds it: the job as a page is sent it, and what
// a page is not sent.
type kept struct {
	Job
	// LiveCmd is Origin.Live.Cmd.
	LiveCmd string `json:"liveCmd,omitempty"`
}

// MarshalJSON writes the job's own JSON with liveCmd added. (Job's own
// MarshalJSON would otherwise be promoted, and write the job alone.)
func (k kept) MarshalJSON() ([]byte, error) {
	job, err := json.Marshal(k.Job)
	if err != nil || k.LiveCmd == "" {
		return job, err
	}
	cmd, err := json.Marshal(k.LiveCmd)
	if err != nil {
		return nil, err
	}
	out := append(job[:len(job)-1:len(job)-1], `,"liveCmd":`...)
	return append(append(out, cmd...), '}'), nil
}

// UnmarshalJSON reads what MarshalJSON wrote.
func (k *kept) UnmarshalJSON(data []byte) error {
	if err := json.Unmarshal(data, &k.Job); err != nil {
		return err
	}
	var more struct {
		LiveCmd string `json:"liveCmd"`
	}
	if err := json.Unmarshal(data, &more); err != nil {
		return err
	}
	k.LiveCmd = more.LiveCmd
	return nil
}

func (s *fileStore) Load() ([]Job, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	data, err := os.ReadFile(s.path)
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	var file struct {
		Jobs []kept `json:"jobs"`
	}
	if err := json.Unmarshal(data, &file); err != nil {
		aside := s.path + ".unreadable"
		if moved := os.Rename(s.path, aside); moved != nil {
			return nil, fmt.Errorf("transfers: %s cannot be read: %w", s.path, err)
		}
		return nil, fmt.Errorf("transfers: %s cannot be read, and is now %s: %w", s.path, filepath.Base(aside), err)
	}
	jobs := make([]Job, 0, len(file.Jobs))
	for _, k := range file.Jobs {
		job := k.Job
		if job.Origin.Live != nil {
			job.Origin.Live.Cmd = k.LiveCmd
		}
		jobs = append(jobs, job)
	}
	return jobs, nil
}

func (s *fileStore) Save(jobs []Job) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	file := struct {
		Jobs []kept `json:"jobs"`
	}{Jobs: make([]kept, 0, len(jobs))}
	for _, job := range jobs {
		k := kept{Job: job}
		if job.Origin.Live != nil {
			k.LiveCmd = job.Origin.Live.Cmd
		}
		file.Jobs = append(file.Jobs, k)
	}
	data, err := json.MarshalIndent(file, "", "  ")
	if err != nil {
		return err
	}
	dir := filepath.Dir(s.path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(dir, ".transfers-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if err := tmp.Chmod(0o600); err != nil {
		tmp.Close()
		return err
	}
	if _, err := tmp.Write(append(data, '\n')); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), s.path)
}

// MemoryStore keeps jobs only as long as the process: for tests and for a
// server run without a data directory. It starts out holding jobs.
func MemoryStore(jobs ...Job) Store { return &memoryStore{kept: cloneJobs(jobs)} }

type memoryStore struct {
	mu   sync.Mutex
	kept []Job
}

func (s *memoryStore) Load() ([]Job, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return cloneJobs(s.kept), nil
}

func (s *memoryStore) Save(jobs []Job) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.kept = cloneJobs(jobs)
	return nil
}

// cloneJobs is a copy of jobs that shares nothing with it.
func cloneJobs(jobs []Job) []Job {
	out := make([]Job, len(jobs))
	for i, job := range jobs {
		job.Origin = job.Origin.clone()
		out[i] = job
	}
	return out
}
