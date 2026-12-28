package com.ray.flowmeter.familysync

import android.content.Context

object FamilySyncGraph {
    @Volatile
    private var repositoryInstance: FamilySyncRepository? = null

    fun getRepository(context: Context): FamilySyncRepository {
        return repositoryInstance ?: synchronized(this) {
            repositoryInstance ?: FamilySyncRepository.create(context.applicationContext).also {
                repositoryInstance = it
            }
        }
    }
}
