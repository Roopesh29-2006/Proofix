MATCH (r:Run)-[t:TESTED]->(e:Endpoint)
RETURN e.id AS endpoint, r.id AS run, r.date AS date, r.users AS users, r.seconds AS seconds,
       t.p95 AS p95Ms, t.errors AS errors
ORDER BY users, date, run
