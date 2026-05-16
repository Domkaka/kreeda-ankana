package com.kreedaankana.data.repository

import android.util.Log
import com.google.firebase.firestore.FirebaseFirestore
import com.kreedaankana.data.local.dao.*
import com.kreedaankana.data.local.entities.*
import com.kreedaankana.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed class Result<out T> {
    data class Success<T>(val data: T) : Result<T>()
    data class Error(val message: String) : Result<Nothing>()
    object Loading : Result<Nothing>()
}

@Singleton
class KreedaRepository @Inject constructor(
    private val firestore: FirebaseFirestore,
    private val teamDao: TeamDao,
    private val slotDao: SlotDao,
    private val challengeDao: ChallengeDao,
    private val matchResultDao: MatchResultDao
) {
    private val TAG = "KreedaRepository"
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val teamsCol      get() = firestore.collection("teams")
    private val slotsCol      get() = firestore.collection("slots")
    private val challengesCol get() = firestore.collection("challenges")
    private val resultsCol    get() = firestore.collection("results")

    /** Try Firebase with 5s timeout; on any failure just return null silently */
    private suspend fun <T> tryFirebase(block: suspend () -> T): T? =
        withTimeoutOrNull(5_000L) {
            try { block() } catch (e: Exception) {
                Log.w(TAG, "Firebase unavailable: ${e.message}")
                null
            }
        }

    // ── Teams ─────────────────────────────────────────────────────────────────

    suspend fun createTeam(team: Team): Result<Team> {
        return try {
            val localId = UUID.randomUUID().toString()
            val withId  = team.copy(id = localId)
            // Save to Room DB instantly — no network needed
            teamDao.insertTeam(withId.toEntity())
            // Sync to Firebase in background
            bgScope.launch { tryFirebase { teamsCol.document(localId).set(withId).await() } }
            Result.Success(withId)
        } catch (e: Exception) {
            Log.e(TAG, "createTeam", e)
            Result.Error(e.message ?: "Failed to create team")
        }
    }

    fun observeTeams(): Flow<List<Team>> {
        bgScope.launch { syncTeamsFromFirebase() }
        return teamDao.getAllTeams().map { list -> list.map { it.toModel() } }
    }

    private suspend fun syncTeamsFromFirebase() {
        tryFirebase {
            val snap = teamsCol.orderBy("wins",
                com.google.firebase.firestore.Query.Direction.DESCENDING).get().await()
            val teams = snap.documents.mapNotNull { it.toObject(Team::class.java) }
            if (teams.isNotEmpty()) { teamDao.clearAll(); teamDao.insertAll(teams.map { it.toEntity() }) }
        }
    }

    // ── Slots ─────────────────────────────────────────────────────────────────

    suspend fun bookSlot(slot: Slot, teamId: String, teamName: String, village: String): Result<Slot> {
        return try {
            val slotId = "${slot.date}_${slot.startTime}_${slot.sport}"
            // Local conflict check
            val existing = slotDao.getSlotById(slotId)
            if (existing != null && existing.status == SlotStatus.BOOKED.name) {
                return Result.Error("This slot is already booked by ${existing.teamName}!")
            }
            val booked = slot.copy(
                id = slotId, status = SlotStatus.BOOKED.name,
                teamId = teamId, teamName = teamName, village = village
            )
            slotDao.insertSlot(booked.toEntity())
            bgScope.launch {
                tryFirebase {
                    firestore.runTransaction { tx ->
                        val snap = tx.get(slotsCol.document(slotId))
                        val remote = snap.toObject(Slot::class.java)
                        if (remote != null && remote.status == SlotStatus.BOOKED.name && remote.teamId != teamId)
                            throw Exception("Conflict on server")
                        tx.set(slotsCol.document(slotId), booked)
                    }.await()
                }
            }
            Result.Success(booked)
        } catch (e: Exception) {
            Log.e(TAG, "bookSlot", e)
            Result.Error(e.message ?: "Booking failed")
        }
    }

    fun observeSlots(fromDate: String): Flow<List<Slot>> {
        bgScope.launch { syncSlotsFromFirebase(fromDate) }
        return slotDao.getSlotsFromDate(fromDate).map { list -> list.map { it.toModel() } }
    }

    private suspend fun syncSlotsFromFirebase(fromDate: String) {
        tryFirebase {
            val snap = slotsCol.whereGreaterThanOrEqualTo("date", fromDate).get().await()
            val slots = snap.documents.mapNotNull { it.toObject(Slot::class.java) }
            if (slots.isNotEmpty()) slotDao.insertAll(slots.map { it.toEntity() })
        }
    }

    // ── Challenges ────────────────────────────────────────────────────────────

    suspend fun postChallenge(challenge: Challenge): Result<Challenge> {
        return try {
            val localId = UUID.randomUUID().toString()
            val withId  = challenge.copy(id = localId)
            challengeDao.insertChallenge(withId.toEntity())
            bgScope.launch { tryFirebase { challengesCol.document(localId).set(withId).await() } }
            Result.Success(withId)
        } catch (e: Exception) {
            Log.e(TAG, "postChallenge", e)
            Result.Error(e.message ?: "Failed to post challenge")
        }
    }

    suspend fun acceptChallenge(
        challengeId: String, acceptorTeamId: String, acceptorTeamName: String
    ): Result<Unit> {
        return try {
            val existing = challengeDao.getChallengeById(challengeId)
            if (existing != null) {
                challengeDao.insertChallenge(
                    existing.copy(
                        status = ChallengeStatus.ACCEPTED.name,
                        acceptorTeamId = acceptorTeamId,
                        acceptorTeamName = acceptorTeamName
                    )
                )
            }
            bgScope.launch {
                tryFirebase {
                    challengesCol.document(challengeId).update(
                        mapOf("status" to ChallengeStatus.ACCEPTED.name,
                              "acceptorTeamId" to acceptorTeamId,
                              "acceptorTeamName" to acceptorTeamName)
                    ).await()
                }
            }
            Result.Success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "acceptChallenge", e)
            Result.Error(e.message ?: "Failed to accept challenge")
        }
    }

    fun observeChallenges(): Flow<List<Challenge>> {
        bgScope.launch { syncChallengesFromFirebase() }
        return challengeDao.getOpenChallenges().map { list ->
            list.map { e ->
                Challenge(id = e.id, challengerTeamId = e.challengerTeamId,
                    challengerTeamName = e.challengerTeamName, challengerVillage = e.challengerVillage,
                    sport = e.sport, date = e.date, startTime = e.startTime, endTime = e.endTime,
                    caption = e.caption, status = e.status,
                    acceptorTeamId = e.acceptorTeamId, acceptorTeamName = e.acceptorTeamName)
            }
        }
    }

    private suspend fun syncChallengesFromFirebase() {
        tryFirebase {
            val snap = challengesCol.whereEqualTo("status", ChallengeStatus.OPEN.name).get().await()
            val list = snap.documents.mapNotNull { it.toObject(Challenge::class.java) }
            if (list.isNotEmpty()) { challengeDao.clearAll(); challengeDao.insertAll(list.map { it.toEntity() }) }
        }
    }

    // ── Results ───────────────────────────────────────────────────────────────

    suspend fun postResult(result: MatchResult): Result<MatchResult> {
        return try {
            val localId = UUID.randomUUID().toString()
            val withId  = result.copy(id = localId)
            matchResultDao.insertResult(withId.toEntity())
            bgScope.launch {
                tryFirebase {
                    resultsCol.document(localId).set(withId).await()
                    if (withId.winnerId.isNotEmpty()) {
                        val loserId = if (withId.winnerId == withId.team1Id) withId.team2Id else withId.team1Id
                        teamsCol.document(withId.winnerId)
                            .update("wins", com.google.firebase.firestore.FieldValue.increment(1)).await()
                        if (loserId.isNotEmpty())
                            teamsCol.document(loserId)
                                .update("losses", com.google.firebase.firestore.FieldValue.increment(1)).await()
                    }
                }
            }
            Result.Success(withId)
        } catch (e: Exception) {
            Log.e(TAG, "postResult", e)
            Result.Error(e.message ?: "Failed to post result")
        }
    }

    fun observeResults(): Flow<List<MatchResult>> {
        bgScope.launch { syncResultsFromFirebase() }
        return matchResultDao.getRecentResults().map { list ->
            list.map { e ->
                MatchResult(id = e.id, team1Name = e.team1Name, team1Village = e.team1Village,
                    team1Score = e.team1Score, team2Name = e.team2Name, team2Village = e.team2Village,
                    team2Score = e.team2Score, sport = e.sport, date = e.date, winnerName = e.winnerName)
            }
        }
    }

    private suspend fun syncResultsFromFirebase() {
        tryFirebase {
            val snap = resultsCol
                .orderBy("postedAt", com.google.firebase.firestore.Query.Direction.DESCENDING)
                .limit(50).get().await()
            val list = snap.documents.mapNotNull { it.toObject(MatchResult::class.java) }
            if (list.isNotEmpty()) { matchResultDao.clearAll(); matchResultDao.insertAll(list.map { it.toEntity() }) }
        }
    }
}

// ── Extension mappers ─────────────────────────────────────────────────────────

fun Team.toEntity() = TeamEntity(id = id, name = name, captainName = captainName,
    captainPhone = captainPhone, village = village, sport = sport, wins = wins, losses = losses)

fun TeamEntity.toModel() = Team(id = id, name = name, captainName = captainName,
    captainPhone = captainPhone, village = village, sport = sport, wins = wins, losses = losses)

fun Slot.toEntity() = SlotEntity(id = id, date = date, startTime = startTime, endTime = endTime,
    sport = sport, status = status, teamId = teamId, teamName = teamName, village = village)

fun SlotEntity.toModel() = Slot(id = id, date = date, startTime = startTime, endTime = endTime,
    sport = sport, status = status, teamId = teamId, teamName = teamName, village = village)

fun Challenge.toEntity() = ChallengeEntity(id = id, challengerTeamId = challengerTeamId,
    challengerTeamName = challengerTeamName, challengerVillage = challengerVillage, sport = sport,
    date = date, startTime = startTime, endTime = endTime, caption = caption, status = status,
    acceptorTeamId = acceptorTeamId, acceptorTeamName = acceptorTeamName)

fun MatchResult.toEntity() = MatchResultEntity(id = id, team1Name = team1Name,
    team1Village = team1Village, team1Score = team1Score, team2Name = team2Name,
    team2Village = team2Village, team2Score = team2Score, sport = sport, date = date, winnerName = winnerName)
