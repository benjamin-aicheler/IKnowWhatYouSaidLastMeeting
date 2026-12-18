// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class TranscriptUpdateResult(
    val updated: Boolean,
    val supersededProtocolGeneration: Long? = null
)

data class ArtifactDeleteResult(
    val cancelledGeneration: Long,
    val meetingRemoved: Boolean
)

@Dao
interface MeetingDao {

    // endTime = 0 marks a recording that is still running, so it never shows up as a meeting.
    @Query("SELECT * FROM meetings WHERE endTime > 0 ORDER BY startTime DESC")
    fun getAllMeetings(): Flow<List<MeetingEntity>>

    @Query("SELECT * FROM meetings WHERE endTime = 0")
    suspend fun getUnfinishedMeetings(): List<MeetingEntity>

    @Query("SELECT audioFilePath FROM meetings WHERE audioFilePath IS NOT NULL")
    suspend fun getAllAudioPaths(): List<String>

    @Query("SELECT * FROM meetings WHERE id = :id")
    fun getMeetingById(id: Long): Flow<MeetingEntity?>

    @Query("SELECT * FROM meetings WHERE id = :id")
    suspend fun getMeetingByIdDirect(id: Long): MeetingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMeeting(meeting: MeetingEntity): Long

    @Query("UPDATE meetings SET title = :title WHERE id = :id")
    suspend fun updateTitle(id: Long, title: String)

    // Invalidate dependent results in the same guarded write, including in-flight protocols.
    // IS NOT compares NULL safely when storing the first transcript after an explicit deletion.
    @Query("""
        UPDATE meetings SET
            protocol = CASE WHEN transcript IS NOT :transcript THEN NULL ELSE protocol END,
            protocolGeneration = protocolGeneration + CASE WHEN transcript IS NOT :transcript THEN 1 ELSE 0 END,
            protocolError = CASE WHEN transcript IS NOT :transcript THEN NULL ELSE protocolError END,
            transcript = :transcript,
            transcriptError = NULL
        WHERE id = :id AND transcriptGeneration = :generation
    """)
    suspend fun updateTranscript(id: Long, transcript: String, generation: Long): Int

    @Transaction
    suspend fun updateTranscriptAndReportSupersededProtocol(
        id: Long,
        transcript: String,
        generation: Long
    ): TranscriptUpdateResult {
        val before = getMeetingByIdDirect(id) ?: return TranscriptUpdateResult(updated = false)
        if (before.transcriptGeneration != generation) {
            return TranscriptUpdateResult(updated = false)
        }
        val changed = before.transcript != transcript
        val rows = updateTranscript(id, transcript, generation)
        return TranscriptUpdateResult(
            updated = rows > 0,
            supersededProtocolGeneration = if (rows > 0 && changed) before.protocolGeneration else null
        )
    }

    @Query("UPDATE meetings SET protocol = :protocol, protocolError = NULL WHERE id = :id AND protocolGeneration = :generation")
    suspend fun updateProtocol(id: Long, protocol: String, generation: Long): Int

    @Query("UPDATE meetings SET transcriptError = :error WHERE id = :id AND transcriptGeneration = :generation")
    suspend fun updateTranscriptError(id: Long, error: String?, generation: Long): Int

    @Query("UPDATE meetings SET protocolError = :error WHERE id = :id AND protocolGeneration = :generation")
    suspend fun updateProtocolError(id: Long, error: String?, generation: Long): Int

    @Query(
        """
        UPDATE meetings SET
            audioFilePath = NULL,
            isDamaged = 0,
            transcriptError = NULL,
            transcriptGeneration = transcriptGeneration + 1
        WHERE id = :id
        """
    )
    suspend fun clearRecording(id: Long)

    @Query("UPDATE meetings SET transcript = NULL, transcriptError = NULL, transcriptGeneration = transcriptGeneration + 1 WHERE id = :id")
    suspend fun clearTranscript(id: Long)

    @Query("UPDATE meetings SET protocol = NULL, protocolError = NULL, protocolGeneration = protocolGeneration + 1 WHERE id = :id")
    suspend fun clearProtocol(id: Long)

    @Transaction
    suspend fun deleteRecording(id: Long): ArtifactDeleteResult? {
        val current = getMeetingByIdDirect(id) ?: return null
        return if (!current.hasTranscript && !current.hasProtocol) {
            deleteMeeting(id)
            ArtifactDeleteResult(
                cancelledGeneration = current.transcriptGeneration,
                meetingRemoved = true
            )
        } else {
            clearRecording(id)
            ArtifactDeleteResult(
                cancelledGeneration = current.transcriptGeneration,
                meetingRemoved = false
            )
        }
    }

    @Transaction
    suspend fun deleteTranscript(id: Long): ArtifactDeleteResult? {
        val current = getMeetingByIdDirect(id) ?: return null
        return if (!current.hasAudio && !current.hasProtocol) {
            deleteMeeting(id)
            ArtifactDeleteResult(
                cancelledGeneration = current.transcriptGeneration,
                meetingRemoved = true
            )
        } else {
            clearTranscript(id)
            ArtifactDeleteResult(
                cancelledGeneration = current.transcriptGeneration,
                meetingRemoved = false
            )
        }
    }

    @Transaction
    suspend fun deleteProtocol(id: Long): ArtifactDeleteResult? {
        val current = getMeetingByIdDirect(id) ?: return null
        return if (!current.hasAudio && !current.hasTranscript) {
            deleteMeeting(id)
            ArtifactDeleteResult(
                cancelledGeneration = current.protocolGeneration,
                meetingRemoved = true
            )
        } else {
            clearProtocol(id)
            ArtifactDeleteResult(
                cancelledGeneration = current.protocolGeneration,
                meetingRemoved = false
            )
        }
    }

    @Query("UPDATE meetings SET endTime = :endTime, isDamaged = :isDamaged WHERE id = :id")
    suspend fun finishMeeting(id: Long, endTime: Long, isDamaged: Boolean = false)

    @Query("DELETE FROM meetings WHERE id = :id")
    suspend fun deleteMeeting(id: Long)
}
