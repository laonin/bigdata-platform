# R45 已脫敏事件摘錄

由 report.py 解析本次三個隔離實例，保留關鍵事件。首欄為相對 grace_start 的毫秒數。poll_end 的 1、3 分別是 RUNNING_STATE、CANCELED_STATE。spark_end 僅列出對應的 cancelled 作業，spark_done 是對應 stage 的 TaskKilled。

## scheduler

```text
TRACE 20b698d8-8e48-4a54-9bd6-3ec44b8f6fb0 pid 1510 t0 2026-12-30T07:15:13.383+00:00 wait minus deadline ms 53.77
 -4313.52 normal_poll                 -
 -3461.19 poll_end                    2
 -3450.44 normal_poll                 -
     0.00 grace_start                 -
  1551.08 poll_end                    1
  1651.32 cancel_call                 -
  1704.36 spark_cancelOp              4943ef26-7c16-4702-bcf6-bdaf34e1c12a
  1717.74 poll_end                    3
  1717.79 canceled_state              -
  1731.36 spark_closeOp               4943ef26-7c16-4702-bcf6-bdaf34e1c12a
  1756.36 spark_end                   33
  1805.41 Connection.close_end        -
  1805.78 atexit                      -
  1811.64 pipe_QUERY_CANCELLED        -
  1824.36 spark_done                  34
  1943.22 reaped                      1
  1943.25 joined                      ok
  1943.28 decision                    query=1,uncertain=0,pipe=0
EVIDENCE 20b698d8-8e48-4a54-9bd6-3ec44b8f6fb0 TIMEOUT query=1,uncertain=0,pipe=0 ['statement 1 affected 0', 'QUERY_CANCELLED', 'SQL_CANCEL_CONFIRMED']
TRACE 1dc4cf3e-33b1-409d-a35f-c79ed9d0bac5 pid 1709 t0 2026-12-30T07:15:26.371+00:00 wait minus deadline ms 17.23
 -4319.69 normal_poll                 -
     0.00 grace_start                 -
   686.50 poll_end                    1
   788.19 cancel_call                 -
   791.88 spark_cancelOp              821d5dfa-42a5-4ab1-8d6c-f1d2f15bcdcf
   810.88 spark_end                   42
   814.44 poll_end                    3
   814.48 canceled_state              -
   819.88 spark_closeOp               821d5dfa-42a5-4ab1-8d6c-f1d2f15bcdcf
   827.88 spark_done                  46
   828.99 Connection.close_end        -
   829.25 atexit                      -
   832.11 pipe_QUERY_CANCELLED        -
   921.47 reaped                      1
   921.50 joined                      ok
   921.53 decision                    query=1,uncertain=0,pipe=0
EVIDENCE 1dc4cf3e-33b1-409d-a35f-c79ed9d0bac5 TIMEOUT query=1,uncertain=0,pipe=0 ['QUERY_CANCELLED', 'SQL_CANCEL_CONFIRMED']
TRACE d677f90a-55e0-461b-9337-ed10c5f6076d pid 1822 t0 2026-12-30T07:15:35.211+00:00 wait minus deadline ms 43.64
 -4239.91 normal_poll                 -
     0.00 grace_start                 -
   772.36 poll_end                    1
   872.56 cancel_call                 -
   873.32 spark_cancelOp              2248ae42-5695-47f0-8f6b-e41cf97cb92e
   875.41 poll_end                    3
   875.43 canceled_state              -
   887.32 spark_closeOp               2248ae42-5695-47f0-8f6b-e41cf97cb92e
   904.32 spark_end                   44
   928.09 Connection.close_end        -
   928.44 atexit                      -
   931.55 pipe_QUERY_CANCELLED        -
   941.32 spark_done                  51
  1027.74 reaped                      1
  1027.76 joined                      ok
  1027.78 decision                    query=1,uncertain=0,pipe=0
EVIDENCE d677f90a-55e0-461b-9337-ed10c5f6076d TIMEOUT query=1,uncertain=0,pipe=0 ['QUERY_CANCELLED', 'SQL_CANCEL_CONFIRMED']
```

## sweep

```text
TRACE timeout5 pid 586 t0 2026-12-30T07:17:00.413+00:00 wait minus deadline ms 31.86
 -4259.89 normal_poll                 -
     0.00 grace_start                 -
   836.43 spark_closeOp               b85650e1-1556-492f-b7f5-cb60b7a22bad
   844.99 Connection.close_end        -
   888.92 atexit                      -
   941.43 spark_end                   4
   947.43 spark_done                  6
  1024.18 reaped                      1
  1024.23 joined                      ok
  1024.25 decision                    query=0,uncertain=0,pipe=0
  1024.26 fallback                    -
EVIDENCE timeout5 SQL_CANCEL_UNCONFIRMED query=0,uncertain=0,pipe=0 ['SQL_EXECUTION_FAILED', 'SQL_CANCEL_UNCONFIRMED']
TRACE late pid 691 t0 2026-12-30T07:17:06.510+00:00 wait minus deadline ms -19995.79
 -4137.24 normal_poll                 -
     0.00 grace_start                 -
   867.63 poll_end                    1
   969.61 cancel_call                 -
  1018.44 spark_cancelOp              85c15a1e-4a33-42ea-9137-7ea5d3328893
  1039.44 spark_done                  12
  1041.44 spark_end                   6
  1043.72 poll_end                    3
  1043.76 canceled_state              -
  1054.44 spark_closeOp               85c15a1e-4a33-42ea-9137-7ea5d3328893
  1072.88 Connection.close_end        -
  1073.22 atexit                      -
  1076.78 pipe_QUERY_CANCELLED        -
  1138.33 reaped                      1
  1138.36 joined                      ok
  1138.38 decision                    query=1,uncertain=0,pipe=0
EVIDENCE late KILLED query=1,uncertain=0,pipe=0 ['QUERY_CANCELLED', 'SQL_CANCEL_CONFIRMED']
TRACE edge0 pid 760 t0 2026-12-30T07:17:10.778+00:00 wait minus deadline ms -22016.58
 -2252.71 normal_poll                 -
     0.00 grace_start                 -
  2754.29 poll_end                    1
  2854.49 cancel_call                 -
  2854.95 spark_cancelOp              d75a6076-7ca6-4db7-a50a-970c22089c77
  2857.50 poll_end                    3
  2857.53 canceled_state              -
  2872.95 spark_closeOp               d75a6076-7ca6-4db7-a50a-970c22089c77
  2884.95 spark_end                   8
  2887.95 spark_done                  18
  2906.59 Connection.close_end        -
  2906.86 atexit                      -
  2913.20 pipe_QUERY_CANCELLED        -
  2984.87 reaped                      1
  2984.89 joined                      ok
  2984.91 decision                    query=1,uncertain=0,pipe=0
EVIDENCE edge0 KILLED query=1,uncertain=0,pipe=0 ['QUERY_CANCELLED', 'SQL_CANCEL_CONFIRMED']
TRACE edge1 pid 842 t0 2026-12-30T07:17:16.643+00:00 wait minus deadline ms -22193.46
 -2273.31 normal_poll                 -
     0.00 grace_start                 -
  2747.80 poll_end                    1
  2848.04 cancel_call                 -
  2849.50 spark_cancelOp              072a483b-5147-43fb-b01e-8c6d0d2db29e
  2854.07 poll_end                    3
  2854.15 canceled_state              -
  2868.50 spark_closeOp               072a483b-5147-43fb-b01e-8c6d0d2db29e
  2874.50 spark_done                  23
  2881.50 spark_end                   10
  2927.99 Connection.close_end        -
  2928.35 atexit                      -
  2932.72 pipe_QUERY_CANCELLED        -
  3000.23 grace_expired               -
  3035.09 reaped                      1
  3035.12 joined                      ok
  3035.14 decision                    query=1,uncertain=1,pipe=0
supervisor grace expired 3000.23 ms
EVIDENCE edge1 SQL_CANCEL_UNCONFIRMED query=1,uncertain=1,pipe=0 ['QUERY_CANCELLED', 'SQL_CANCEL_UNCONFIRMED']
```

## timer

```text
TRACE timer0 pid 565 t0 2026-12-30T07:18:40.009+00:00 wait minus deadline ms 15.83
 -2076.47 poll_end                    1
 -1976.24 normal_poll                 -
     0.00 grace_start                 -
  3000.44 grace_expired               -
  3038.17 reaped                      -9
  3039.35 joined                      ok
  3039.40 decision                    query=0,uncertain=1,pipe=0
  3057.70 spark_closeOp               a66526f3-18dd-494e-ac19-ec83aa59b7cf
  3141.70 spark_end                   4
  3163.70 spark_done                  8
supervisor grace expired 3000.44 ms
EVIDENCE timer0 SQL_CANCEL_UNCONFIRMED query=0,uncertain=1,pipe=0 ['SQL_CANCEL_UNCONFIRMED']
TRACE timer1 pid 747 t0 2026-12-30T07:18:51.306+00:00 wait minus deadline ms 33.38
 -2195.89 poll_end                    1
 -2095.66 normal_poll                 -
     0.00 grace_start                 -
  2906.42 poll_end                    1
  3000.23 grace_expired               -
  3006.71 cancel_call                 -
  3049.19 reaped                      -9
  3049.38 joined                      ok
  3049.41 decision                    query=0,uncertain=1,pipe=0
  3061.61 spark_cancelOp              2d0f13a7-436c-4798-a3f2-fa4527f9cb54
  3083.61 spark_closeOp               2d0f13a7-436c-4798-a3f2-fa4527f9cb54
  3089.61 spark_done                  14
  3090.61 spark_end                   6
supervisor grace expired 3000.23 ms
EVIDENCE timer1 SQL_CANCEL_UNCONFIRMED query=0,uncertain=1,pipe=0 ['SQL_CANCEL_UNCONFIRMED']
TRACE timer2 pid 922 t0 2026-12-30T07:19:02.558+00:00 wait minus deadline ms 39.08
 -2050.85 poll_end                    1
 -1950.45 normal_poll                 -
     0.00 grace_start                 -
  3000.27 grace_expired               -
  3056.12 reaped                      -9
  3056.24 joined                      ok
  3056.26 decision                    query=0,uncertain=1,pipe=0
  3057.03 spark_closeOp               b3b85f08-8b67-4e90-8d55-7c203082115d
  3083.03 spark_end                   8
  3109.03 spark_done                  20
supervisor grace expired 3000.27 ms
EVIDENCE timer2 SQL_CANCEL_UNCONFIRMED query=0,uncertain=1,pipe=0 ['SQL_CANCEL_UNCONFIRMED']
TRACE timer3 pid 1095 t0 2026-12-30T07:19:13.847+00:00 wait minus deadline ms 41.68
 -2135.47 poll_end                    1
 -2032.27 normal_poll                 -
     0.00 grace_start                 -
  2969.75 poll_end                    1
  3004.21 grace_expired               -
  3058.29 reaped                      -9
  3058.50 joined                      ok
  3058.53 decision                    query=0,uncertain=1,pipe=0
  3090.47 spark_closeOp               f349f62d-4ca9-4de2-b8df-bba3017d6aab
  3101.47 spark_end                   10
  3112.47 spark_done                  26
supervisor grace expired 3004.21 ms
EVIDENCE timer3 SQL_CANCEL_UNCONFIRMED query=0,uncertain=1,pipe=0 ['SQL_CANCEL_UNCONFIRMED']
TRACE timer4 pid 1274 t0 2026-12-30T07:19:25.133+00:00 wait minus deadline ms 12.83
 -1920.32 poll_end                    1
 -1818.64 normal_poll                 -
     0.00 grace_start                 -
  3000.20 grace_expired               -
  3061.44 reaped                      -9
  3061.50 joined                      ok
  3061.52 decision                    query=0,uncertain=1,pipe=0
  3189.12 spark_closeOp               5abb8fbe-3d3c-42c1-bcdb-770a50607325
  3208.12 spark_done                  32
  3213.12 spark_end                   12
supervisor grace expired 3000.2 ms
EVIDENCE timer4 SQL_CANCEL_UNCONFIRMED query=0,uncertain=1,pipe=0 ['SQL_CANCEL_UNCONFIRMED']
TRACE timer5 pid 1449 t0 2026-12-30T07:19:36.496+00:00 wait minus deadline ms 28.59
 -2378.49 poll_end                    1
 -2276.95 normal_poll                 -
     0.00 grace_start                 -
  2731.66 poll_end                    1
  2831.91 cancel_call                 -
  2833.29 spark_cancelOp              1c201a4c-ab5b-4d3f-899c-ccaa9bc0e65f
  2853.40 poll_end                    3
  2853.46 canceled_state              -
  2856.29 spark_end                   14
  2864.29 spark_done                  38
  2867.29 spark_closeOp               1c201a4c-ab5b-4d3f-899c-ccaa9bc0e65f
  2916.62 Connection.close_end        -
  2916.98 atexit                      -
  2921.63 pipe_QUERY_CANCELLED        -
  3000.19 grace_expired               -
  3022.08 reaped                      1
  3022.11 joined                      ok
  3022.14 decision                    query=1,uncertain=1,pipe=0
supervisor grace expired 3000.19 ms
EVIDENCE timer5 SQL_CANCEL_UNCONFIRMED query=1,uncertain=1,pipe=0 ['QUERY_CANCELLED', 'SQL_CANCEL_UNCONFIRMED']
```
