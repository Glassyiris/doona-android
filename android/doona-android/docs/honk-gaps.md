# honk gaps in the Android client

Keep the control or field in place until the client can populate it. Each row lists the Kotlin files that carry its `honk-gap:<id>` comment, relative to `app/src/main/kotlin/dev/doona/android`. When a site is wired, remove its marker and path together. Multiple occurrences in one file count as one site. Check the ledger with `python3 tools/check-honk-gaps.py` from `android/doona-android`.

## Release blockers

`tun-reload` has no client marker: honk can refuse a reload under TUN. A generic apply or refresh failure does not identify that cause.

| ID | Sites | Current behavior and wiring condition |
| --- | --- | --- |

## Approved scope

The owner approved these capabilities. A proposed route or payload below is not part of honk's current contract.

| ID | Sites | Current behavior and wiring condition |
| --- | --- | --- |
| local-network | `feature/subscriptions/SubscriptionImports.kt` `feature/nodes/NodesViewModel.kt` `feature/policies/PoliciesViewModel.kt` `feature/policies/GroupViewModel.kt` `app/AppContainer.kt` | Literal addresses can be checked before import, and before a manual refresh of a subscription fetched by the `direct` route. Native imports and refreshes need a `local_network` denial for hostnames and routes through a group; probes need that cause per member. After a grant, retry only the affected import, refresh or probe. The running tunnel asks for nothing: honk reports no per-connection local-network cause, so a connection through a node on the local network that Android refused cannot prompt the permission. |
| daily-usage | `feature/model/RvUsage.kt` `feature/stats/RvStatsScreen.kt` | 今日用量, 已用流量 and the 下載 and 上傳 tiles draw honk's bytes per hour (`/x-honk/runtime/usage`, `granularity=hour`) by the phone's local hour. honk keeps no per-hour connection count, so 連線次數 keeps its empty state and 「—」. Fill it when an hour bucket carries one. |

## Deferred

| ID | Sites | Current behavior and wiring condition |
| --- | --- | --- |
| score-evidence | `feature/nodes/ui/RvScoreCard.kt` `feature/policies/RvGroupPage.kt` `feature/stats/StatsMapping.kt` | 統計's 綜合評分 card shows honk's `runtime.score` trial totals, summed over the Score groups, and the group page's combined Score card shows the group's `evaluated/candidates` coverage. honk gives these per group, summed over TCP and UDP, with no per-network settled state, waits, challengers or relative speed, so split cards keep 「—」 and each choice's state stays unknown. Fill them when honk reports evidence per network. |

## Proposals and other client gaps

These rows record client behavior and wiring conditions, not approved API changes. Existing optional fields can also be absent from a response.

| ID | Sites | Current behavior and wiring condition |
| --- | --- | --- |
| node-history | `designsystem/rv/RvLatency.kt` `feature/model/HonkNodes.kt` `feature/nodes/RvNodeDetail.kt` `feature/nodes/RvNodesPage.kt` `feature/nodes/ui/RvNodeChips.kt` `feature/policies/RvPolicyScreen.kt` | Latest latency and its moving average can give a delta, not a sequence of samples. Stability ranking and history need per-node measurements over time. |
| node-order | `feature/policies/PoliciesViewModel.kt` | Policies keeps its own display order. Use a native order if honk supplies one. |
| group-create | `feature/policies/RvGroupEditPage.kt` | The new-group form cannot commit its policy, members and outbounds. Enable Create when the client can write and validate the new group. |
| sub-interval | `feature/settings/RvSettingsScreen.kt` `feature/settings/SettingsRoute.kt` `feature/subscriptions/RvSubDetail.kt` | honk sets a subscription's interval through `PATCH /x-honk/providers/{id}` (`update_interval`, seconds), but no provider response returns it. A subscription's 自動更新 shows 「—」 and offers the presets with none chosen, for a subscription declared in the main file only; 設定's 更新間隔 names no subscription and stays disabled. Show the current interval when a provider response carries it. |
| sub-import-progress | `feature/subscriptions/RvSubAdd.kt` | The import indicator is indeterminate. Show downloaded bytes and a fraction only when the operation reports progress and a total. |
| sub-refresh-state | `feature/subscriptions/SubDetailViewModel.kt` | 立即更新 is disabled only while this page's own refresh runs; a refresh started from the list is refused by honk (409, Busy banner). Show it as running when a provider reports its refresh in flight. |
| node-link-preview | `feature/subscriptions/RvAddNode.kt` | Local checks do not give parsed names, importable counts, skipped lines or core diagnostics. Fill these from a read-only preview, not a create call. |
| config-compat | `feature/config/RvConfigOverviewPage.kt` | The skipped and partly applied counts show no value. The 已略過 list maps the warnings honk reports for omitted DNS rules, unparsed node and subscription entries, ignored group filters and unknown statements, each in its file; a row opens its line only when honk gives one. Other warnings (for example an ignored node option) are not listed, so the list is not complete. Show the counts when honk reports what it skipped and applied in part. |
| config-template-create | `feature/config/ConfigRoutes.kt` | Template and draft choices remain visible. Enable creation when the chosen template and options can be validated, previewed and committed. |
| template-impact | `feature/policies/RvTemplatePages.kt` | The preview lacks added, changed, removed and retained rules and groups. Apply the reviewed candidate against its accepted source revision. |
| effective-export | `feature/policies/EffectiveConfigRoute.kt` | Copy and Export require credential-free effective routing text from the committed generation, including outbounds and rule provenance. A merged source backup is not that text. |
| rev-restored-from | `feature/config/RvConfigHistoryPage.kt` `feature/config/RvConfigRevisionPage.kt` | Show the restore source revision when reported. Its parent is not necessarily the restore source. |
| native-stream | `feature/diagnostics/DiagRoutes.kt` `feature/diagnostics/RvStreamScreens.kt` | Honk serves `/logs` and `/events` as SSE, and `NativeApi` has only the one-shot `call`, so 日誌檢視 and 事件 open with faded controls and say the stream is not connected. Wire both pages when the JNI seam has a cancellable streaming call that delivers events in order with their ids, resumes with `Last-Event-ID` and reports a gap (BACKEND-HANDOFF.md). |
| dns-stats | `feature/diagnostics/DiagRoutes.kt` | Honk keeps no DNS statistics, so DNS 統計 counts the newest five pages of `/dns/log` (up to 1,000 records) and its caption says how many of the retained records that is. Use honk's totals when it serves them. |
| runtime-mode | `feature/activity/RvActivityScreen.kt`, `feature/policies/RvPolicyScreen.kt`, `feature/policies/RvEffectiveConfigPage.kt` | 活動, 策略 and 生效設定 take the mode (and 活動 and 策略 全域's pin) from honk's `/x-honk/runtime/mode` only, not from the engine's or the settings' mode. Until honk answers that read, or after it fails, 活動's hero caption, its outbound card's 出站模式 row and main node, 策略's mode line and 生效設定's mode row show 「—」; 活動's card and 策略 keep 規則's rows, 策略's segmented control picks none, and the mode action stays disabled. They fill in once honk answers. |

Geo status and the update schedule are available whenever the embedded management API is ready, including in Standby. Only a running VPN arms the Android update timer.
