package io.github.rey5137.topolith.core;

/** The diagnostic codes of the catalog (reference/90-catalog.md), each with its severity. */
@Incubating
public enum TopolithCode {
    TL0001(Severity.FAILURE),
    TL0002(Severity.FAILURE),
    TL0003(Severity.FAILURE),
    TL0004(Severity.FAILURE),
    TL0005(Severity.FAILURE),
    TL0006(Severity.FAILURE),
    TL0007(Severity.FAILURE),
    TL0008(Severity.FAILURE),
    TL0009(Severity.FAILURE),
    TL0010(Severity.WARNING),
    TL0011(Severity.WARNING),
    TL0012(Severity.FAILURE),
    TL0013(Severity.FAILURE),
    TL0014(Severity.WARNING),
    TL0015(Severity.WARNING),
    TL0016(Severity.FAILURE),
    TL0017(Severity.FAILURE),
    TL0018(Severity.FAILURE),
    TL0019(Severity.FAILURE),
    TL0020(Severity.FAILURE),
    TL0021(Severity.FAILURE),
    TL0022(Severity.FAILURE),
    TL0023(Severity.WARNING),
    TL0024(Severity.FAILURE),
    TL0025(Severity.FAILURE),
    TL0026(Severity.FAILURE),
    TL0027(Severity.FAILURE),
    TL0028(Severity.FAILURE),
    TL0029(Severity.FAILURE),
    TL0030(Severity.FAILURE),
    TL0031(Severity.FAILURE),
    TL0032(Severity.FAILURE),
    TL0033(Severity.FAILURE),
    TL0034(Severity.FAILURE),
    TL0035(Severity.WARNING),
    TL0036(Severity.FAILURE),
    TL0037(Severity.FAILURE),
    TL0038(Severity.FAILURE),
    TL0039(Severity.FAILURE),
    TL0040(Severity.FAILURE),
    TL0041(Severity.FAILURE),
    TL0042(Severity.FAILURE),
    TL0043(Severity.FAILURE),
    TL0044(Severity.FAILURE),
    TL0045(Severity.WARNING),
    TL0046(Severity.WARNING),
    TL0047(Severity.FAILURE),
    TL0048(Severity.FAILURE),
    TL0049(Severity.FAILURE),
    TL0050(Severity.FAILURE),
    TL0051(Severity.WARNING),
    TL0052(Severity.FAILURE),
    TL0053(Severity.FAILURE),
    TL0054(Severity.FAILURE),
    TL0055(Severity.FAILURE),
    TL0056(Severity.FAILURE),
    TL0057(Severity.FAILURE),
    TL0058(Severity.FAILURE),
    TL0059(Severity.FAILURE),
    TL0060(Severity.FAILURE),
    TL0061(Severity.WARNING),
    TL0062(Severity.FAILURE),
    TL0063(Severity.FAILURE),
    TL0064(Severity.FAILURE),
    TL0065(Severity.FAILURE),
    TL0066(Severity.FAILURE),
    TL0067(Severity.FAILURE),
    TL0068(Severity.FAILURE),
    TL0069(Severity.FAILURE),
    TL0070(Severity.FAILURE),
    TL0071(Severity.FAILURE),
    TL0072(Severity.FAILURE),
    TL0073(Severity.FAILURE),
    TL0074(Severity.FAILURE),
    TL0075(Severity.FAILURE),
    TL0076(Severity.FAILURE),
    TL0077(Severity.FAILURE),
    TL0078(Severity.WARNING),
    TL0079(Severity.FAILURE),
    TL0080(Severity.FAILURE),
    TL0081(Severity.FAILURE),
    TL0082(Severity.FAILURE),
    TL0083(Severity.FAILURE),
    TL0084(Severity.FAILURE),
    TL0085(Severity.FAILURE),
    TL0086(Severity.FAILURE),
    TL0087(Severity.FAILURE),
    TL0088(Severity.FAILURE),
    TL0089(Severity.FAILURE),
    TL0090(Severity.FAILURE),
    TL0091(Severity.FAILURE),
    TL0092(Severity.FAILURE),
    TL0093(Severity.FAILURE),
    TL0094(Severity.FAILURE),
    TL0095(Severity.FAILURE),
    TL0096(Severity.FAILURE),
    TL0097(Severity.FAILURE),
    TL0098(Severity.FAILURE),
    TL0099(Severity.FAILURE),
    TL0100(Severity.FAILURE),
    TL0101(Severity.FAILURE),
    TL0102(Severity.FAILURE);

    /** Whether a diagnostic fails the operation or is only reported. */
    @Incubating
    public enum Severity {
        FAILURE,
        WARNING
    }

    private final Severity severity;

    TopolithCode(Severity severity) {
        this.severity = severity;
    }

    /** The stable code, such as {@code TL0006}. */
    public String id() {
        return name();
    }

    /**
     * The severity of the code unless a later layer overrides it (D-38); {@link Diagnostic#severity()} carries the
     * effective one.
     */
    public Severity defaultSeverity() {
        return severity;
    }
}
