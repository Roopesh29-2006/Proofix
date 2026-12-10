MATCH (e:Endpoint {method: $method, path: $path})<-[t:TESTED]-(r:Run)
WITH r, t ORDER BY t.p95 DESC LIMIT 1
OPTIONAL MATCH (r)-[f:FOUND]->(x:Finding)
OPTIONAL MATCH (x)-[:AT]->(m:Method)
OPTIONAL MATCH (m)-[q:QUERIES]->(tb:Table)
RETURN r.id AS slowestRun, r.users AS users, t.p95 AS p95Ms, x.kind AS finding,
       m.class + '.' + m.name AS at, tb.name AS tbl, f.callsPerRequest AS dbCallsPerRequest,
       f.stepCallsPerRequest AS callsFromStep, f.selfShare AS waitShare
