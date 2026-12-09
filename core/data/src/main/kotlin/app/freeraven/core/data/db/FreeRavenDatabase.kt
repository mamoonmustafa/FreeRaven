package app.freeraven.core.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [
        BotEntity::class,
        ConversationEntity::class,
        ConversationParticipantEntity::class,
        MessageEntity::class,
        AgentEntity::class,
        TaskEntity::class,
        MemoryEntity::class,
        CapabilityEntity::class,
        AuditEntryEntity::class,
        ModelEntity::class,
        RuleEntity::class,
        SkillEntity::class,
        SkillOverrideEntity::class,
        ReportEntity::class,
        PhotoEntity::class,
    ],
    // v1: FreeRaven 0.3.0, the first build that may be installed. From here on every change needs a migration.
    // v3 (0.6.0): bots.avatarIcon.
    version = 3,
    exportSchema = true,
    autoMigrations = [androidx.room.AutoMigration(from = 1, to = 2), androidx.room.AutoMigration(from = 2, to = 3)],
)
@TypeConverters(Converters::class)
abstract class FreeRavenDatabase : RoomDatabase() {
    abstract fun bots(): BotDao
    abstract fun conversations(): ConversationDao
    abstract fun messages(): MessageDao
    abstract fun agents(): AgentDao
    abstract fun tasks(): TaskDao
    abstract fun memories(): MemoryDao
    abstract fun capabilities(): CapabilityDao
    abstract fun audit(): AuditDao
    abstract fun models(): ModelDao
    abstract fun rules(): RuleDao
    abstract fun skills(): SkillDao
    abstract fun reports(): ReportDao
    abstract fun photos(): PhotoDao

    companion object {
        const val NAME = "freeraven.db"
    }
}
