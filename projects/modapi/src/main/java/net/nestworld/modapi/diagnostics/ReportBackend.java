package net.nestworld.modapi.diagnostics;

/** <b>PLATFORM PROVIDER SPI — not part of the public Mod API.</b> Implemented by NestWorld Core; mods use
 *  {@link NestWorldReports}. See docs/contracts/ReportSections.md, section "Mod API facade". */
public interface ReportBackend {
    /** Register or replace the section {@code fullId} ("report.&lt;mod&gt;.&lt;name&gt;"). */
    void register(String fullId, int minOpLevel, ReportSectionProvider provider);

    void unregister(String fullId);
}
