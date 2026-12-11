MATCH (r:Run)-[f:FOUND]->(x:Finding)
OPTIONAL MATCH (x)-[:AT]->(m:Method)
RETURN r.id AS run, x.kind AS kind, x.role AS role, x.summary AS summary, m.id AS atMethod,
       f.callsPerRequest AS callsPerRequest, f.stepCallsPerRequest AS stepCallsPerRequest,
       f.selfShare AS selfShare, f.totalMsPerRequest AS totalMsPerRequest
ORDER BY run, kind
