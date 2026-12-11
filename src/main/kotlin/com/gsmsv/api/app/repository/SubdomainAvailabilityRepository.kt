package com.gsmsv.api.app.repository

interface SubdomainAvailabilityRepository {
    fun existsByName(name: String): Boolean
}
