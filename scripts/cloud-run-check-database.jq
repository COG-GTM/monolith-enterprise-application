def literal($name):
  [.env[]? | select(.name == $name and .valueFrom == null and .valueSource == null) | .value] |
  select(length == 1) | .[0] | strings;

($connection | test("^[^:]+:[^:]+:[a-z][a-z0-9-]{0,97}\\z")) and
(literal($url) | startswith("jdbc:mysql:///snowman?") and
  (split("?")[1] | split("&") | map(select(startswith("cloudSqlInstance=")))) == ["cloudSqlInstance=" + $connection]) and
(literal($user) == $account)
