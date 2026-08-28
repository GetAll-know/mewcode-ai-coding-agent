package com.codepilot.evolution.atom;

import java.util.Comparator;
import java.util.List;

public final class AtomRanges {
    private AtomRanges() { }

    public static void validateContinuousCoverage(List<TrajectoryAtom> atoms,
                                                  long firstSeq, long endSeqExclusive) {
        if (atoms == null || atoms.isEmpty()) throw new IllegalArgumentException("atoms are required");
        var sorted = atoms.stream().sorted(Comparator.comparingLong(TrajectoryAtom::startSeq)).toList();
        if (sorted.getFirst().startSeq() != firstSeq
                || sorted.getLast().endSeqExclusive() != endSeqExclusive)
            throw new IllegalArgumentException("atoms do not cover trajectory EOF boundaries");
        long expected = firstSeq;
        for (TrajectoryAtom atom : sorted) {
            if (atom.startSeq() != expected) throw new IllegalArgumentException("atom ranges overlap or contain a gap at seq " + expected);
            expected = atom.endSeqExclusive();
        }
    }
}
