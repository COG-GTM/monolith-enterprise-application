def literal($name):
  [.env[]? | select(.name == $name)] |
  select(length == 1) | .[0] | select(.valueFrom == null and .valueSource == null) | .value | strings;

def values($name):
  map(split("=") | select((.[0] | ascii_downcase) == $name) | .[1:] | join("="));

any(literal($password); length > 0) as $has_password |

($connection | test("^[^:]+:[^:]+:[a-z][a-z0-9-]{0,97}\\z")) and
(literal($url) | startswith("jdbc:mysql:///snowman?") and
  (split("?") | select(length == 2) | .[1] | split("&") |
    map(select(startswith("cloudSqlInstance="))) == ["cloudSqlInstance=" + $connection] and
    ($has_password or
      (values("socketfactory") == ["com.google.cloud.sql.mysql.SocketFactory"] and
       (values("enableiamauth") | map(ascii_downcase)) == ["true"])))) and
(literal($user) == $account)
