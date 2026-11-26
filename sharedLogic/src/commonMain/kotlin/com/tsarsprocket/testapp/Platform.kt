package com.tsarsprocket.testapp

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform