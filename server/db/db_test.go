package db

import (
	"context"
	"errors"
	"testing"
)

func count(t *testing.T, scan func(dest ...any) error) int {
	t.Helper()
	var n int
	if err := scan(&n); err != nil {
		t.Fatalf("counting: %v", err)
	}
	return n
}

// A ReadTx is one view: a write committed between two of its statements is not
// seen by the second. That is the whole reason it exists — nine reads of a
// user's state must not straddle somebody's transaction.
func TestReadTxIsOneConsistentView(t *testing.T) {
	ctx := context.Background()
	d := openTestDB(t)
	err := d.InTx(ctx, func(tx Tx) error {
		if _, err := tx.Exec(ctx, `CREATE TABLE t (v INTEGER NOT NULL)`); err != nil {
			return err
		}
		_, err := tx.Exec(ctx, `INSERT INTO t (v) VALUES (?)`, 1)
		return err
	})
	if err != nil {
		t.Fatalf("seeding: %v", err)
	}

	err = d.ReadTx(ctx, func(tx Tx) error {
		if got := count(t, tx.QueryRow(ctx, `SELECT COUNT(*) FROM t`).Scan); got != 1 {
			t.Errorf("first read = %d rows, want 1", got)
		}
		// The writer is not blocked by the open read, and commits.
		if err := d.InTx(ctx, func(w Tx) error {
			_, err := w.Exec(ctx, `INSERT INTO t (v) VALUES (?)`, 2)
			return err
		}); err != nil {
			return err
		}
		if got := count(t, tx.QueryRow(ctx, `SELECT COUNT(*) FROM t`).Scan); got != 1 {
			t.Errorf("second read = %d rows, want the view the first read saw (1)", got)
		}
		return nil
	})
	if err != nil {
		t.Fatalf("ReadTx: %v", err)
	}
	if got := count(t, d.ReadRow(ctx, `SELECT COUNT(*) FROM t`).Scan); got != 2 {
		t.Errorf("after the read transaction = %d rows, want 2", got)
	}
}

func TestReadTxReturnsFnError(t *testing.T) {
	d := openTestDB(t)
	want := errors.New("boom")
	if err := d.ReadTx(context.Background(), func(Tx) error { return want }); !errors.Is(err, want) {
		t.Errorf("ReadTx error = %v, want %v", err, want)
	}
}
