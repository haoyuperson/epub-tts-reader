package com.tingshu.reader.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "books",
    indices = [Index(value = ["contentHash"], unique = true)],
)
data class BookEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val author: String?,
    /** Absolute path of the private copy of the book file (EPUB, TXT or MOBI). */
    val filePath: String,
    val coverPath: String?,
    /** SHA-256 of the file, used to detect duplicate imports. */
    val contentHash: String,
    /** Sentence count of every chapter, in chapter order. */
    val chapterSentenceCounts: List<Int>,
    val addedAt: Long,
) {
    val progressCalculator: BookProgress get() = BookProgress(chapterSentenceCounts)
}

@Entity(
    tableName = "reading_progress",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class ProgressEntity(
    @PrimaryKey val bookId: Long,
    val chapterIndex: Int,
    val sentenceIndex: Int,
    /** 0..1 */
    val fraction: Float,
    val finished: Boolean,
    val updatedAt: Long,
) {
    val position: ReadingPosition get() = ReadingPosition(chapterIndex, sentenceIndex)
}

data class BookWithProgress(
    @Embedded val book: BookEntity,
    @Relation(parentColumn = "id", entityColumn = "bookId")
    val progress: ProgressEntity?,
) {
    val position: ReadingPosition get() = progress?.position ?: ReadingPosition.START
    val fraction: Float get() = progress?.fraction ?: 0f
}

@Dao
interface BookDao {
    @Transaction
    @Query(
        """SELECT books.* FROM books LEFT JOIN reading_progress ON books.id = reading_progress.bookId
           ORDER BY COALESCE(reading_progress.updatedAt, books.addedAt) DESC""",
    )
    fun observeShelf(): Flow<List<BookWithProgress>>

    @Transaction
    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun getWithProgress(id: Long): BookWithProgress?

    @Transaction
    @Query("SELECT * FROM books WHERE id = :id")
    fun observeWithProgress(id: Long): Flow<BookWithProgress?>

    @Query("SELECT * FROM books WHERE contentHash = :hash LIMIT 1")
    suspend fun findByHash(hash: String): BookEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(book: BookEntity): Long

    @Query("DELETE FROM books WHERE id = :id")
    suspend fun delete(id: Long)

    @Upsert
    suspend fun saveProgress(progress: ProgressEntity)
}

class Converters {
    @TypeConverter
    fun intListToString(list: List<Int>): String = list.joinToString(",")

    @TypeConverter
    fun stringToIntList(value: String): List<Int> =
        if (value.isEmpty()) emptyList() else value.split(',').map { it.toInt() }
}

@Database(entities = [BookEntity::class, ProgressEntity::class], version = 1, exportSchema = true)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "tingshu.db").build()
    }
}
