package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.Deployment
import org.springframework.data.jpa.repository.JpaRepository

interface DeploymentRepository : JpaRepository<Deployment, String>
