package com.gsmsv.api.global.lifecycle

import org.springframework.data.jpa.repository.JpaRepository

interface LifecycleStateRepository : JpaRepository<LifecycleState, String>
