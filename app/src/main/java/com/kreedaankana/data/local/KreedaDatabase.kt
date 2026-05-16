package com.kreedaankana.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import com.kreedaankana.data.local.dao.*
import com.kreedaankana.data.local.entities.*

@Database(
    entities = [TeamEntity::class, SlotEntity::class, ChallengeEntity::class, MatchResultEntity::class],
    version = 1,
    exportSchema = false
)
abstract class KreedaDatabase : RoomDatabase() {
    abstract fun teamDao(): TeamDao
    abstract fun slotDao(): SlotDao
    abstract fun challengeDao(): ChallengeDao
    abstract fun matchResultDao(): MatchResultDao
}
