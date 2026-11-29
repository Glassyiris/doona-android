# honk gaps in the Android client

Keep the control or field in place until the client can populate it. Each row lists the Kotlin files that carry its `honk-gap:<id>` comment, relative to `app/src/main/kotlin/dev/doona/android`. When a site is wired, remove its marker and path together. Multiple occurrences in one file count as one site. Check the ledger with `python3 tools/check-honk-gaps.py` from `android/doona-android`.

## Release blockers

`tun-reload` has no client marker: honk can refuse a reload under TUN. A generic apply or refresh failure does not identify that cause.

| ID | Sites | Current behavior and wiring condition |
| --- | --- | --- |
| native-mode | `feature/activity/ActivityRoute.kt` `feature/activity/RvActivityHeader.kt` `feature/policies/PoliciesViewModel.kt` | Activity displays the mode without a setter; Policies uses the engine setter. Switch both to native reads and writes when honk enables `/x-honk/runtime/mode`, currently gated with 404. |

## Approved scope

The owner approved these capabilities. A proposed route or payload below is not part of honk's current contract.

| ID | Sites | Current behavior and wiring condition |
| --- | --- | --- |
| hops-exit | `feature/nodes/RvNodeDetail.kt` `feature/policies/RvGroupEditPage.kt` `feature/subscriptions/RvAddNode.kt` | Support chain creation and deletion, `hops` on nodes and `exit` on groups. Enable the chain tab and populate both rows when honk supports them. |
| node-host | `feature/model/HonkNodes.kt` `feature/nodes/RvNodeDetail.kt` | Server, port and TLS are unknown. Map `server`, `port` and `tls` from node endpoints, not `stream_transport`. |
| local-network | `feature/subscriptions/SubscriptionImports.kt` `feature/nodes/NodesViewModel.kt` `feature/policies/PoliciesViewModel.kt` `feature/policies/GroupViewModel.kt` | Literal addresses can be checked before import, and before a manual refresh of a subscription fetched by the `direct` route. Native imports and refreshes need a `local_network` denial for hostnames and routes through a group; probes need that cause per member. After a grant, retry only the affected import, refresh or probe. |
| rev-content | `feature/config/ConfigViewModels.kt` | Restore activates a revision without its file contents. Proposed `files: [{path, content}]` on historical revisions would allow a diff. |
| rev-name | `feature/config/RvConfigHistoryPage.kt` `feature/config/RvConfigRevisionPage.kt` | Keep the name row and Rename menu disabled until honk can read and write revision names. Proposed write: `PATCH /x-honk/config/revisions/{rev}` with nullable `name`. |
| daily-usage | `designsystem/rv/RvUsageChart.kt` `feature/activity/ActivityModel.kt` `feature/activity/RvHomeCards.kt` `feature/stats/RvStatsCards.kt` `feature/stats/RvStatsScreen.kt` `feature/stats/StatsMapping.kt` | Keep the empty charts and unavailable counts. Persist usage in honk's state database. Proposed `/runtime/usage` hour buckets carry a timestamp, uploaded and downloaded bytes, and a connection count. Sum them by local date on the phone. |
| conn-uid | `feature/connections/ConnectionsModel.kt` `feature/connections/RvConnectionDetailScreen.kt` `feature/connections/RvConnectionsScreen.kt` | Honk needs the connection owner UID from the embedder; the proposed connection field is nullable `owner_uid`. Resolve it to app labels, icons and filters. A process name alone cannot identify a package. |
| conn-rule | `feature/connections/RvConnectionDetailScreen.kt` | Show the matched rule and its list position independently when known. Do not infer position from the connection ID. |

## Deferred

| ID | Sites | Current behavior and wiring condition |
| --- | --- | --- |
| rule-bytes | `feature/activity/ActivityModel.kt` `feature/activity/RvActivityOutbound.kt` `feature/policies/HonkRuleText.kt` `feature/policies/RvPolicyParts.kt` | Activity and Policies have no per-rule byte totals. Populate them from rule counters, not the session totals. |
| traffic-1h | `feature/traffic/RvTrafficModel.kt` `feature/traffic/RvTrafficScreen.kt` `feature/traffic/TrafficModel.kt` | Longer ranges and peaks use only the available samples. They need history or peak measurements covering the requested interval. |
| node-address | `feature/report/RvReportScreen.kt` `report/HonkReport.kt` | The report cannot include endpoints and the disclosure switch is disabled. Include reported addresses only with explicit disclosure. |
| node-share | `feature/model/HonkNodes.kt` `feature/nodes/NodesRoute.kt` `feature/nodes/ui/RvRowMenus.kt` `feature/subscriptions/SubscriptionsRoutes.kt` | Copy link stays disabled until a node can export a share link. The create-node route imports links; it cannot export them. Never log the link. |
| score-evidence | `feature/nodes/ui/RvScoreCard.kt` `feature/policies/RvGroupPage.kt` `feature/stats/StatsMapping.kt` `feature/stats/RvStatsScoreCard.kt` | Show the live TCP and UDP choices. The proposed `runtime.score` trial counters and per-member coverage describe comparisons and outcomes that the winners alone cannot supply. |
| export-archive | `feature/config/RvConfigExportSheet.kt` | Archive is disabled. Honk exports one merged file, not the original file tree or a guaranteed credential-free export. |

## Proposals and other client gaps

These rows record client behavior and wiring conditions, not approved API changes. Existing optional fields can also be absent from a response.

| ID | Sites | Current behavior and wiring condition |
| --- | --- | --- |
| node-history | `designsystem/rv/RvLatency.kt` `feature/model/HonkNodes.kt` `feature/nodes/RvNodeDetail.kt` `feature/nodes/RvNodesPage.kt` `feature/nodes/ui/RvNodeChips.kt` `feature/policies/RvPolicyScreen.kt` | Latest latency and its moving average can give a delta, not a sequence of samples. Stability ranking and history need per-node measurements over time. |
| node-order | `feature/policies/PoliciesViewModel.kt` | Policies keeps its own display order. Use a native order if honk supplies one. |
| group-current-node | `feature/policies/RvPolicyParts.kt` | Show the selected leaf node and latency when available. Missing selection or health is not zero latency. |
| group-create | `feature/policies/RvGroupEditPage.kt` | The new-group form cannot commit its policy, members and outbounds. Enable Create when the client can write and validate the new group. |
| group-edit | `feature/policies/RvGroupEditPage.kt` | Existing group names and membership are edited in source. Enable inline edits with a supported writer; warn before replacing dynamic membership with fixed IDs. |
| sub-format-ua | `feature/subscriptions/RvSubDetail.kt` `feature/subscriptions/SubscriptionMapping.kt` | The format is unknown; the client reads the User-Agent from source. Proposed provider fields: `format` and nullable `user_agent`. Do not guess the format from the URL. |
| sub-interval | `feature/settings/RvSettingsScreen.kt` `feature/settings/SettingsRoute.kt` `feature/subscriptions/RvSubDetail.kt` | Honk schedules each subscription's refresh and has no call that reads or sets the interval, so 自動更新 shows 「—」 and cannot be edited. Show and edit the interval when honk exposes it. |
| sub-import-progress | `feature/subscriptions/RvSubAdd.kt` | The import indicator is indeterminate. Show downloaded bytes and a fraction only when the operation reports progress and a total. |
| sub-refresh-state | `feature/subscriptions/SubDetailViewModel.kt` | 立即更新 is disabled only while this page's own refresh runs; a refresh started from the list is refused by honk (409, Busy banner). Show it as running when a provider reports its refresh in flight. |
| node-link-preview | `feature/subscriptions/RvAddNode.kt` | Local checks do not give parsed names, importable counts, skipped lines or core diagnostics. Fill these from a read-only preview, not a create call. |
| config-entry | `feature/config/ConfigMapping.kt` | Includes appear under the entry. Show the include tree when honk identifies each source's parent. |
| config-compat | `feature/config/RvConfigOverviewPage.kt` | The skipped and partly applied counts show no value, and the 已略過 list maps only the DNS omissions. Honk also warns about ignored nodes, entries, group filters and unknown statements; map those warnings before showing the counts. |
| config-create | `feature/config/ConfigRoutes.kt` | The path sheet opens with Create disabled. Honk has `POST /config/sources`, conditional on writable/create capability, a new path and a matching include. Connect the sheet to that operation. |
| config-template-create | `feature/config/ConfigRoutes.kt` | Template and draft choices remain visible. Enable creation when the chosen template and options can be validated, previewed and committed. |
| template-impact | `feature/policies/RvTemplatePages.kt` | The preview lacks added, changed, removed and retained rules and groups. Apply the reviewed candidate against its accepted source revision. |
| effective-export | `feature/policies/EffectiveConfigRoute.kt` | Copy and Export require credential-free effective routing text from the committed generation, including outbounds and rule provenance. A merged source backup is not that text. |
| rev-restored-from | `feature/config/RvConfigHistoryPage.kt` `feature/config/RvConfigRevisionPage.kt` | Show the restore source revision when reported. Its parent is not necessarily the restore source. |
| settings-revision | `feature/settings/RvSettingsScreen.kt` | The settings row displays the store revision when reported; otherwise it stays unknown. |
| policy-config-revision | `feature/policies/RvPolicyScreen.kt` | The configuration row opens even when the store revision is unavailable. Display the number when reported. |
| rule-paused | `feature/policies/HonkPausedRules.kt` | Honk omits commented rules. The client reads paused rules from source until the rule API reports them and their enabled state. |
| geo-updating | `honk/NativeSettings.kt` | An accepted update has an operation. A 409 does not identify the running operation; the client polls `last_checked_at` until the attempt ends. The proposed `updating` field on `/geodata` would report that status. |
| native-stream | `feature/diagnostics/DiagRoutes.kt` `feature/diagnostics/RvStreamScreens.kt` | Honk serves `/logs` and `/events` as SSE, and `NativeApi` has only the one-shot `call`, so 日誌檢視 and 事件 open with faded controls and say the stream is not connected. Wire both pages when the JNI seam has a cancellable streaming call that delivers events in order with their ids, resumes with `Last-Event-ID` and reports a gap (BACKEND-HANDOFF.md). |
| dns-stats | `feature/diagnostics/DiagRoutes.kt` | Honk keeps no DNS statistics, so DNS 統計 counts the newest five pages of `/dns/log` (up to 1,000 records) and its caption says how many of the retained records that is. Use honk's totals when it serves them. |

`geo-offline` has no client marker: reading the update schedule requires a reachable core.
