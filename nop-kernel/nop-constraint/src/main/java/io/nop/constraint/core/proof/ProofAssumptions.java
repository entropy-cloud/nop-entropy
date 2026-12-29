/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Proof assumptions of a {@link ConstraintProofAdapter#solve} call (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} sections 1, 4 and 5).
 *
 * <p>Carries the assumption judgement of the proof goal {@code forall p, x}:</p>
 * <ul>
 *   <li>{@code groundDomain}: the finite enumerated set of concrete ground values ({@code x}
 *       dimension). A null or empty domain means the {@code x} dimension is unconstrained and the
 *       adapter answers {@code UNPROVABLE(MISSING_DOMAIN)} &mdash; it never invents a value.</li>
 *   <li>{@code paramDomains}: per-parameter finite enumerated value sets ({@code p} dimension).
 *       A referenced parameter without an enumerated domain means the {@code p} dimension is
 *       undecidable and the adapter answers {@code UNPROVABLE(MISSING_PARAM)} &mdash; a single
 *       provided parameter value is never treated as a proof of a universally quantified
 *       parameter.</li>
 *   <li>{@code assumedFacts}: names of external facts taken as assumed; an assumed fact proves a
 *       {@code Fact} obligation, an unassumed one is {@code UNPROVABLE(MISSING_FACT)}.</li>
 * </ul>
 *
 * <p>Immutable; every collection component is defensively copied. The {@link #toRecord()} snapshot
 * is written into {@link ProofResult#assumptions()} on every solve.</p>
 */
public record ProofAssumptions(List<Object> groundDomain, Map<String, List<Object>> paramDomains,
                               Set<String> assumedFacts) {

    public ProofAssumptions {
        groundDomain = groundDomain == null ? null : List.copyOf(groundDomain);
        paramDomains = paramDomains == null ? Map.of()
                : Map.copyOf(new LinkedHashMap<>(paramDomains));
        assumedFacts = assumedFacts == null ? Set.of() : Set.copyOf(assumedFacts);
    }

    /** The empty assumption set: no ground domain, no parameter domains, no assumed facts. */
    public static ProofAssumptions empty() {
        return new ProofAssumptions(null, Map.of(), Set.of());
    }

    /** Assumptions with only a finite enumerated ground domain. */
    public static ProofAssumptions ofGroundDomain(List<Object> groundDomain) {
        return new ProofAssumptions(groundDomain, Map.of(), Set.of());
    }

    /** Assumptions with only the given assumed fact names. */
    public static ProofAssumptions ofAssumedFacts(Set<String> assumedFacts) {
        return new ProofAssumptions(null, Map.of(), assumedFacts);
    }

    /** A copy of these assumptions with the given finite enumerated parameter domain. */
    public ProofAssumptions withParamDomain(String param, List<Object> values) {
        Map<String, List<Object>> domains = new LinkedHashMap<>(this.paramDomains);
        domains.put(param, List.copyOf(values));
        return new ProofAssumptions(groundDomain, domains, assumedFacts);
    }

    /** A copy of these assumptions with the given finite enumerated ground domain. */
    public ProofAssumptions withGroundDomain(List<Object> groundDomain) {
        return new ProofAssumptions(groundDomain, paramDomains, assumedFacts);
    }

    /**
     * The recording snapshot written into {@link ProofResult#assumptions()}: domain sizes instead
     * of raw value lists (assumption semantics travel, raw enumerated values stay call-local).
     */
    public Map<String, Object> toRecord() {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("groundDomainSize", groundDomain == null ? -1 : groundDomain.size());
        Map<String, Object> domainSizes = new LinkedHashMap<>();
        for (Map.Entry<String, List<Object>> entry : paramDomains.entrySet())
            domainSizes.put(entry.getKey(), entry.getValue().size());
        record.put("paramDomains", domainSizes);
        record.put("assumedFacts", new ArrayList<>(assumedFacts));
        return Map.copyOf(record);
    }

    @Override
    public String toString() {
        return "ProofAssumptions[groundDomain=" + (groundDomain == null ? "absent" : groundDomain.size())
                + ", paramDomains=" + paramDomains.keySet() + ", assumedFacts=" + assumedFacts + "]";
    }
}
