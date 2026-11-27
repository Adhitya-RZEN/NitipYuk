# Code walkthrough — learning plan (not actual code)
Populate paths, class/method names, excerpts, and test results only after implementation. Each member should run the program, understand full data flow and explain the main concepts independently; formal roles do not establish actual involvement.

| Member | Suggested learning/contribution lane | Evidence to fill |
|---|---|---|
| I Dewa Bagus Widiartha Utama | Socket/ServerSocket, TCP/UDP, framing and streams | Actual review/test/implementation and explanation |
| Mustofa Arif | DB, auth, state transitions, transactions | Actual review/test/implementation and explanation |
| Muhammad Adhitya Nugraha | UI/UX, JavaFX, background networking, state and error handling | Actual design/review/test/implementation and explanation |
| I Made Indra Dwi Payana | Runnable, concurrency, synchronization, race and push | Actual review/test/implementation and explanation |

## Walkthrough questions
1. From JavaFX button click to server response: what calls happen, where are socket streams opened, how is one frame delimited, where is data persisted?
2. Why TCP for order/chat and UDP for discovery? Why does TCP not preserve application message boundaries? Why flush and close streams? How do byte and character streams differ?
3. What thread accepts connections? How many reader/writer tasks may run? What happens to a slow or disconnected client? Why must network I/O not block JavaFX?
4. Why do two runner requests need an atomic update? Explain Java synchronized lock, conditional update, transaction, history, and what happens to loser. Explain how deadlock risks are limited.
5. Who authorizes an order update? What prevents claiming own order, expired offers, and leaked private address? Why hash passwords and why is raw TCP restricted?
6. What if server commits but client loses response? Difference requestId/operationId and how retry avoids duplicates. What survives restart? How does reconnect refresh state?
7. How is receipt transferred and validated? What happens to incomplete or invalid files? Explain P1 limitations and actual demo status.

For each question add actual code location, a short explanation in Indonesian, relevant test, and a reproducible demonstration. Record each member's real tasks/date/evidence/learning notes in a table during development; do not fabricate commit ownership or participation.
