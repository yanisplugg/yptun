package dnspool

const (
	// MinScore and MaxScore bound a resolver's persisted score.
	MinScore = -10
	MaxScore = 10
)

func addScore(current, delta int) int {
	if delta > 0 && current < 0 {
		// A successful probe forgets earlier failures so a recovered resolver is not stuck behind untried ones.
		current = 0
	}
	next := current + delta
	if next < MinScore {
		return MinScore
	}
	if next > MaxScore {
		return MaxScore
	}
	return next
}
