# The portal's one public door: the built UI at /, the backend under /api.
# The bundle is built on the host first (../infra-up.sh), like every jar in this workspace.
FROM nginx:alpine
COPY dist /usr/share/nginx/html
COPY gateway.conf.template /etc/nginx/templates/default.conf.template
# Who answers for each part, as host:port. One process answering for everything is these four set
# to the same address. The filter keeps envsubst away from nginx's own $variables.
ENV SECURITY_UPSTREAM=security:8080 \
    MEMES_UPSTREAM=memes:8083 \
    COMMENTS_UPSTREAM=comments:8085 \
    COLLECTIONS_UPSTREAM=user-collections:8092 \
    NGINX_ENVSUBST_FILTER=_UPSTREAM
EXPOSE 80
