package app.snapsync.composition.app

import app.snapsync.application.encryption.RestoreEventKey
import app.snapsync.application.membership.ClaimStateCheck
import app.snapsync.application.membership.DeliverPendingLeaves
import app.snapsync.application.membership.EnrollDevice
import app.snapsync.application.membership.EnterMembership
import app.snapsync.application.membership.LeaveEvent
import app.snapsync.application.membership.ReconfigureEvent
import app.snapsync.application.membership.RefreshMembership
import app.snapsync.application.membership.RenameEvent
import app.snapsync.entrypoints.MembershipBranch
import app.snapsync.query.membership.JoinDetailsLookup
import app.snapsync.query.membership.MembershipQuery
import app.snapsync.query.membership.SwitchLookup
import kotlinx.coroutines.CoroutineDispatcher

/** The membership's layers: its use cases, its queries, and the branch every trigger reads it through. */
class MembershipGraph(services: ServicesGraph, backend: BackendGraph, lane: CoroutineDispatcher) {
    val enroll: EnrollDevice =
        EnrollDevice(services.shared.membership, services.deviceIdentity, backend.join, services.shared.eventKeyIds)
    val enter: EnterMembership = EnterMembership(services.shared.membership)
    val leave: LeaveEvent = LeaveEvent(services.shared.membership)
    val refresh: RefreshMembership = RefreshMembership(
        services.shared.membership,
        backend.directory,
        services.shared.eventKeyStore,
        services.shared.clock,
    )
    val reconfigure: ReconfigureEvent = ReconfigureEvent(services.shared.membership)
    val rename: RenameEvent = RenameEvent(services.shared.membership, backend.rename, services.shared.eventKeyStore)
    val deliver: DeliverPendingLeaves = DeliverPendingLeaves(services.pendingLeaves, backend.leave)
    val claimState: ClaimStateCheck = ClaimStateCheck(services.eventChecks, services.shared.clock)
    val restoreKey: RestoreEventKey = RestoreEventKey(
        services.shared.membership,
        services.shared.eventKeyStore,
        services.shared.eventKeyIds,
    )
    val query: MembershipQuery = MembershipQuery(services.shared.membership)
    val joinDetails: JoinDetailsLookup = JoinDetailsLookup(backend.directory, services.shared.eventKeyIds, lane)
    val switchLookup: SwitchLookup = SwitchLookup(services.shared.membership, backend.directory, services.shared.clock)

    /** The membership as every trigger reads it. */
    val branch: MembershipBranch = MembershipBranch(query, refresh)
}
