import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  vus: 50,
  duration: '20s',
};

export default function () {
  const response = http.get('http://localhost:8080/api/db-test');

  check(response, {
    'HTTP 200': (r) => r.status === 200,
  });

  sleep(0.1);
}
