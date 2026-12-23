package com.syncore.carlink

object CarLinkApplication {
    @JvmStatic fun getInstance(): android.app.Application = checkNotNull(com.andrerinas.openheadunit.App.instance)
}
