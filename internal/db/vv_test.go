package db

import "testing"

func TestVVCompare(t *testing.T) {
	tests := []struct {
		name string
		a, b VV
		want Order
	}{
		{"both empty", VV{}, VV{}, Equal},
		{"nil and empty", nil, VV{}, Equal},
		{"identical", VV{"a": 2, "b": 1}, VV{"a": 2, "b": 1}, Equal},
		{"a zero entry counts for nothing", VV{"a": 1, "b": 0}, VV{"a": 1}, Equal},
		{"one more change by the same instance", VV{"a": 2}, VV{"a": 1}, Newer},
		{"a change by an instance the other has not heard of", VV{"a": 1, "b": 1}, VV{"a": 1}, Newer},
		{"anything is newer than nothing", VV{"a": 1}, nil, Newer},
		{"behind", VV{"a": 1}, VV{"a": 3}, Older},
		{"nothing is older than anything", nil, VV{"b": 1}, Older},
		{"each has a change the other lacks", VV{"a": 2, "b": 1}, VV{"a": 1, "b": 2}, Concurrent},
		{"disjoint instances", VV{"a": 1}, VV{"b": 1}, Concurrent},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := tt.a.Compare(tt.b); got != tt.want {
				t.Errorf("%v.Compare(%v) = %v, want %v", tt.a, tt.b, got, tt.want)
			}
		})
	}
}

func TestVVMergeAndBumpLeaveTheirArgumentsAlone(t *testing.T) {
	a, b := VV{"a": 2, "b": 1}, VV{"b": 3, "c": 1}
	m := a.Merge(b)
	if m.Compare(VV{"a": 2, "b": 3, "c": 1}) != Equal {
		t.Errorf("Merge = %v", m)
	}
	if m.Compare(a) != Newer || m.Compare(b) != Newer {
		t.Errorf("a merge of two concurrent versions must be newer than both: %v", m)
	}
	bumped := a.Bump("a")
	if bumped["a"] != 3 || a["a"] != 2 {
		t.Errorf("Bump = %v, original now %v", bumped, a)
	}
	if got := VV(nil).Bump("x"); got["x"] != 1 {
		t.Errorf("Bump of nil = %v", got)
	}
	if len(a) != 2 || len(b) != 2 {
		t.Errorf("arguments changed: %v %v", a, b)
	}
}

func TestVVEncoding(t *testing.T) {
	tests := []struct {
		name, in string
		want     VV
	}{
		{"empty object", "{}", VV{}},
		{"empty string", "", VV{}},
		{"not json", "garbage", VV{}},
		{"json null", "null", VV{}},
		{"wrong shape", `["a"]`, VV{}},
		{"a vector", `{"abc":2,"def":1}`, VV{"abc": 2, "def": 1}},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got := decodeVV(tt.in)
			if got == nil || got.Compare(tt.want) != Equal {
				t.Errorf("decodeVV(%q) = %v, want %v", tt.in, got, tt.want)
			}
		})
	}
	if got := (VV{}).encode(); got != "{}" {
		t.Errorf("empty encodes as %q", got)
	}
	if got := decodeVV((VV{"a": 4}).encode()); got["a"] != 4 {
		t.Errorf("round trip = %v", got)
	}
}
