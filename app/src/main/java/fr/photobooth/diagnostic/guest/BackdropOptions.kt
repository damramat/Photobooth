package fr.photobooth.diagnostic.guest

internal enum class BackdropStyle(val label: String) {
    DARK("Anthracite"), WOOD("Bois brun"), FOREST("Vert profond"), SAND("Beige chaud"), NIGHT("Bleu nuit"), CUSTOM("Image importée")
}
internal enum class BackdropPage(val label: String, val defaultStyle: BackdropStyle) {
    HOME("Accueil", BackdropStyle.DARK), REVIEW("Aperçu photo", BackdropStyle.WOOD), RESULT("Fin de séance", BackdropStyle.WOOD)
}
