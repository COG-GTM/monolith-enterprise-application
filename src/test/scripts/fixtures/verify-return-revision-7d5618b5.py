import json
import os
import urllib.error
import urllib.parse
import urllib.request


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def service_host(url):
    host = urllib.parse.urlsplit(url).hostname
    if not host or not host.endswith(".run.app") or url != f"https://{host}":
        raise ValueError("Expected an HTTPS run.app origin")
    return host


def verify(tag_url, service_url, revision):
    if not revision or service_host(tag_url) != f"return-check---{service_host(service_url)}":
        raise ValueError("Expected the return-check tag and exact revision")

    opener = urllib.request.build_opener(NoRedirect)
    audience = urllib.parse.urlencode({"audience": service_url})
    metadata = urllib.request.Request(
        f"http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/identity?{audience}",
        headers={"Metadata-Flavor": "Google"},
    )
    with opener.open(metadata, timeout=10) as response:
        token = response.read().decode()

    def get(path):
        request = urllib.request.Request(
            tag_url + path, headers={"X-Serverless-Authorization": f"Bearer {token}"},
            method="GET",
        )
        with opener.open(request, timeout=10) as response:
            if response.status != 200:
                raise ValueError(f"{path} did not return 200")
            return json.loads(response.read(65536))

    health = get("/health")
    if health.get("status") != "UP" or health.get("revision") != revision:
        raise ValueError("/health did not report UP for the expected revision")
    info = get("/app/info")
    version = info.get("version")
    if type(info.get("id")) is not int or "version" not in info or (
        version is not None and not isinstance(version, str)
    ):
        raise ValueError("/app/info did not return app-info JSON")
    print("Verified /health and /app/info through return-check; expected revision:", revision)


if __name__ == "__main__":
    try:
        verify(os.environ["TAG_URL"], os.environ["SERVICE_URL"], os.environ["EXPECTED_REVISION"])
    except urllib.error.HTTPError as error:
        raise SystemExit(f"Return verification received HTTP {error.code}") from None
    except (KeyError, ValueError, OSError, AttributeError):
        raise SystemExit("Return verification failed: check inputs, connectivity, and endpoint responses") from None
