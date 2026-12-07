#!/bin/sh
# Docker restarts a container that dies (restart: unless-stopped) but not one that hangs: a
# container whose healthcheck fails stays up as "unhealthy". This restarts those.
for id in $(docker ps -q --filter health=unhealthy); do
    name=$(docker inspect -f '{{.Name}}' "$id")
    logger -t glosso-watchdog "restarting unhealthy container $name"
    docker restart "$id" >/dev/null
done
