package xdm.app

/**
 * "Capture every browser download": a `*` in the list of captured file types.
 *
 * This fork's extension takes `*` literally. The one from the browser stores only knows extensions, so it
 * is also sent [COMMON], which leaves it just the rare types and files without an extension.
 */
object CaptureAll {
    const val ANY = "*"

    /** The file types sent to the browser extension for the saved list [types]. */
    fun typesFor(types: List<String>): List<String> =
        if (ANY in types) (types + COMMON).distinctBy { it.uppercase() } else types

    private val COMMON = listOf(
        // archives, disk images and installers
        "7Z", "ACE", "ALZ", "APK", "APKS", "APPIMAGE", "APPX", "APPXBUNDLE", "AR", "ARC", "ARJ", "BIN", "BR", "BZ", "BZ2", "CAB",
        "CPIO", "CRX", "CUE", "DEB", "DMG", "EXE", "FLATPAK", "GZ", "IMG", "IPA", "ISO", "JAR", "LHA", "LZ", "LZ4", "LZH", "LZMA",
        "MDF", "MDS", "MSI", "MSIX", "MSIXBUNDLE", "MSP", "MSU", "NRG", "PKG", "R00", "R01", "RAR", "RPM", "RUN", "SNAP", "TAR",
        "TBZ2", "TGZ", "TXZ", "VDI", "VHD", "VHDX", "VMDK", "WAR", "WIM", "XAPK", "XPI", "XZ", "Z", "Z01", "ZIP", "ZIPX", "ZST",
        // documents and data
        "AZW", "AZW3", "CBR", "CBZ", "CSV", "DB", "DJVU", "DOC", "DOCM", "DOCX", "DOTX", "EPUB", "FB2", "ICS", "JSON", "KEY", "LOG",
        "MD", "MOBI", "NUMBERS", "ODG", "ODP", "ODS", "ODT", "PAGES", "PARQUET", "PDF", "POTX", "PPS", "PPSX", "PPT", "PPTM", "PPTX",
        "PS", "RTF", "SQL", "SQLITE", "TEX", "TSV", "TXT", "VCF", "XLS", "XLSB", "XLSM", "XLSX", "XML", "XPS", "YAML", "YML",
        // audio and video
        "3G2", "3GP", "AAC", "AC3", "AIF", "AIFF", "AMR", "APE", "ASF", "ASS", "AVI", "CDA", "DIVX", "DTS", "F4V", "FLAC", "FLV",
        "M2TS", "M4A", "M4B", "M4V", "MID", "MIDI", "MKA", "MKV", "MOV", "MP3", "MP4", "MPE", "MPEG", "MPG", "MTS", "OGA", "OGG",
        "OGV", "OPUS", "RA", "RM", "RMVB", "SRT", "SUB", "TS", "VOB", "VTT", "WAV", "WEBM", "WMA", "WMV", "WV",
        // images, design and fonts
        "AI", "AVIF", "BLEND", "BMP", "CDR", "CR2", "DNG", "DWG", "DXF", "EPS", "FBX", "FIG", "GIF", "GLB", "GLTF", "HEIC", "HEIF",
        "ICO", "INDD", "JFIF", "JPEG", "JPG", "NEF", "OBJ", "OTF", "PNG", "PSB", "PSD", "RAW", "SKETCH", "SKP", "STEP", "STL", "STP",
        "SVG", "TGA", "TIF", "TIFF", "TTF", "WEBP", "WOFF", "WOFF2", "XCF", "3MF",
        // code, games and everything else that is usually a download
        "ACCDB", "BAK", "BAT", "CFG", "CLASS", "CONF", "DAT", "DLL", "DMP", "GBA", "GGUF", "GPG", "GPX", "INI", "IPYNB", "KML", "KMZ",
        "MDB", "NES", "NDS", "NUPKG", "PAK", "PATCH", "PS1", "PY", "REC", "ROM", "SAV", "SFC", "SH", "SHP", "SIG", "TORRENT", "UTR",
        "VPK", "VSIX", "WHL",
    )
}
