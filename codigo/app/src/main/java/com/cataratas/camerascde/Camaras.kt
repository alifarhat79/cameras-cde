package com.cataratas.camerascde

/**
 * Las cámaras que muestra la app.
 *
 * Cada una es la página oficial de Portal da Cidade Foz. El servidor de video
 * solo deja ver la cámara dentro de ese sitio, por eso se abre la página
 * oficial y la app deja visible solamente el reproductor.
 *
 * Para mostrar otra cámara: cambiar `activa` a true (o agregar una línea con
 * otra dirección de https://foz.portaldacidade.com/cameras-ao-vivo).
 * Con 1 cámara ocupa toda la pantalla; con 2 a 4 se ven en 2x2; con 5 o 6, en 3x2.
 */
data class Camara(val nombre: String, val url: String, val activa: Boolean = true)

object Camaras {
    private const val BASE = "https://foz.portaldacidade.com/cameras-ao-vivo/"

    val todas = listOf(
        Camara("Aduana Ponte da Amizade", BASE + "br-277-aduana-ponte-da-amizade"),
        Camara("BR-277 Sentido Ponte da Amizade", BASE + "br-277-sentido-ponte-da-amizade"),
        Camara("Ponte da Amizade - Sentido Brasil", BASE + "ponte-da-amizade-sentido-brasil"),
        Camara("Ponte da Amizade - Sentido Paraguai", BASE + "ponte-da-amizade-sentido-paraguai"),
        Camara("Ponte da Integração - Sentido Paraguai", BASE + "ponte-da-integracao-sentido-paraguai"),
        Camara("Ponte Tancredo Neves - Sentido Argentina", BASE + "ponte-tancredo-neves-sentido-argentina"),
    )

    val activas: List<Camara> get() = todas.filter { it.activa }
}
