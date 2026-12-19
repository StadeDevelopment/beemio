package dev.stade.beemio.ui.i18n

data class LicenseStrings(
    val title: String,
    val subtitle: String,
    val intro: String,
    val licenseLabel: String,
    val copyrightLabel: String,
    val sourceLabel: String,
    val includesLabel: String,
    val nativeLabel: String,
    val textsLabel: String,
    val loading: String,
    val unavailable: String,
)

val EnglishLicenses = LicenseStrings(
    title = "Open source licenses",
    subtitle = "Components, licenses and notices",
    intro = "Beemio is built with the open source components below. Everything here ships inside the app and works offline.",
    licenseLabel = "License",
    copyrightLabel = "Copyright",
    sourceLabel = "Source",
    includesLabel = "Includes",
    nativeLabel = "Native libraries",
    textsLabel = "License texts",
    loading = "Loading…",
    unavailable = "The license list could not be read from the app package.",
)

val TurkishLicenses = LicenseStrings(
    title = "Açık kaynak lisansları",
    subtitle = "Bileşenler, lisanslar ve bildirimler",
    intro = "Beemio aşağıdaki açık kaynak bileşenlerle geliştirildi. Buradaki her şey uygulamanın içinde gelir ve çevrimdışı çalışır.",
    licenseLabel = "Lisans",
    copyrightLabel = "Telif hakkı",
    sourceLabel = "Kaynak",
    includesLabel = "İçerdikleri",
    nativeLabel = "Yerel kitaplıklar",
    textsLabel = "Lisans metinleri",
    loading = "Yükleniyor…",
    unavailable = "Lisans listesi uygulama paketinden okunamadı.",
)
