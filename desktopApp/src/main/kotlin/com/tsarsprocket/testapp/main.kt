package com.tsarsprocket.testapp

import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "SprocketsCache",
    ) {
        App()
    }
}